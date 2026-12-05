package com.max2idea.android.limbo.socketvideo;

import android.util.Log;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * 极简 RFB (VNC) 客户端，专门用来读 QEMU {@code -vnc unix:...} 推过来的画面，
 * 并把键盘/鼠标事件写回去。
 *
 * <p>只实现「够内置界面用」的部分：
 * <ul>
 *   <li>协议版本取 3.3 / 3.7 / 3.8（按服务端回的版本自动降级）</li>
 *   <li>安全类型：None / VNC Authentication（DES 挑战-应答）</li>
 *   <li>编码：Raw / CopyRect；像素格式固定 32bpp 小端，省掉格式换算</li>
 *   <li>伪编码：DesktopSize（分辨率变化）</li>
 * </ul>
 *
 * <p><b>为什么不用 ZRLE</b>：QEMU 只要看到客户端声明了 ZRLE 就会优先用它。
 * ZRLE 的 CPIXEL 在 32bpp/24depth 下是 3 字节且子编码取值有专门语义
 * （128 = Plain RLE，130~255 = 带调色板的 RLE），之前那套解码在这里对不上，
 * 结果 QEMU 推来的数据流被解错、直接抛异常断连，界面就停在黑屏。
 * 目前只声明 Raw：解码简单、不会解错，局域网/本机 Unix 套接字带宽足够。
 * 后续若要省带宽，再按 RFC 6143 补齐 ZRLE 后再把它加回编码列表。
 */
public final class RfbClient {

    private static final String TAG = "RfbClient";

    /** 客户端要求的像素格式：32bpp、真彩、小端、R/G/B 三通道各 8 位。 */
    private static final byte[] PIXEL_FORMAT_32 = {
            32,                               // bits-per-pixel
            24,                               // depth
            0,                                // big-endian = 0（小端，按 int 直接读）
            1,                                // true-colour
            0, (byte) 0xFF,                   // red-max   = 255（大端 uint16）
            0, (byte) 0xFF,                   // green-max = 255
            0, (byte) 0xFF,                   // blue-max  = 255
            16, 8, 0,                         // red / green / blue shift
            0, 0, 0                           // padding
    };

    private static final int ENC_RAW = 0;
    private static final int ENC_COPY_RECT = 1;
    private static final int ENC_DESKTOP_SIZE = -223;
    private static final int ENC_LAST_RECT = -224;

    /** 帧/状态回调，全部从读线程触发。 */
    public interface RfbListener {
        /**
         * @param argb  ARGB 像素（0xFFRRGGBB），长度 = width*height，公式 y*width+x
         * @param rect  本次变化的区域 {x, y, w, h}；整屏时就是 {0,0,width,height}
         */
        void onFrame(int[] argb, int width, int height, int[] rect);

        void onDesktopSize(int width, int height);

        void onStatus(String message);

        void onError(String message);
    }

    private final RfbListener listener;
    private final Object writeLock = new Object();

    private BlockingSocket sock;
    private InputStream in;
    private OutputStream out;
    private volatile boolean closed;

    private int width;
    private int height;
    private int[] frame = new int[0];

    private final byte[] io4 = new byte[4];

    public RfbClient(RfbListener listener) {
        this.listener = listener;
    }

    // ------------------------------------------------------------------
    // 连接
    // ------------------------------------------------------------------

    /** 连接 QEMU 的 Unix 域套接字（{@code -vnc unix:...}）。 */
    public void connectUnix(java.io.File file, String password) throws IOException {
        UnixSockets.UnixSocketConnection conn = UnixSockets.connect(file);
        sock = new StreamPairSocket(conn.getInputStream(), conn.getOutputStream(), conn::close);
        in = sock.getInputStream();
        out = sock.getOutputStream();
        handshake(password);
    }

    /** 连接外部 VNC 服务端（TCP），用于调试或替代外部查看器。 */
    public void connectTcp(String host, int port, String password) throws IOException {
        Socket s = new Socket();
        s.setTcpNoDelay(true);
        s.connect(new InetSocketAddress(host, port), 5000);
        sock = new StreamSocket(s);
        in = sock.getInputStream();
        out = sock.getOutputStream();
        handshake(password);
    }

    // ------------------------------------------------------------------
    // 握手
    // ------------------------------------------------------------------

    private void handshake(String password) throws IOException {
        byte[] ver = new byte[12];
        readFully(ver, 0, 12);
        String version = new String(ver, StandardCharsets.US_ASCII);
        if (!version.startsWith("RFB ")) {
            throw new IOException("不是 RFB 协议: " + version.trim());
        }
        int major = parseVersion(version, 4, 7);
        int minor = parseVersion(version, 8, 11);
        if (major != 3) {
            throw new IOException("不支持的 RFB 版本: " + version.trim());
        }
        int v = minor >= 8 ? 8 : (minor >= 7 ? 7 : 3);
        writeFully(("RFB 003.00" + v + "\n").getBytes(StandardCharsets.US_ASCII));

        String pw = password == null ? "" : password;
        if (pw.length() > 8) pw = pw.substring(0, 8); // RFB 3.8 语义

        if (v == 3) {
            int secType = readU8();
            if (secType == 2) {
                vncAuth(pw);
            } else if (secType != 1) {
                throw new IOException("不支持的安全类型: " + secType);
            }
        } else {
            int numSec = readU8();
            if (numSec <= 0) {
                throw new IOException("服务端拒绝连接（安全类型为 0）");
            }
            byte[] types = new byte[numSec];
            readFully(types, 0, numSec);
            boolean vnc = false;
            boolean none = false;
            for (byte t : types) {
                if (t == 2) vnc = true;
                if (t == 1) none = true;
            }
            if (vnc) {
                writeFully(new byte[]{2});
                vncAuth(pw);
            } else if (none) {
                writeFully(new byte[]{1});
            } else {
                throw new IOException("服务端不接受 None/VNC 认证");
            }
        }

        // SecurityResult：3.8 才一定会发；QEMU 3.7 也会带一个 ok
        if (v >= 7) {
            int result = readU32s();
            if (result != 0) {
                String reason = "";
                if (v >= 8) {
                    try {
                        reason = readString();
                    } catch (IOException ignored) {
                    }
                }
                throw new IOException(reason.isEmpty() ? "认证失败" : reason);
            }
        }

        // ClientInit shared=1
        writeFully(new byte[]{1});

        // ServerInit：width(2) height(2) pixel-format(16) name-length(4) name
        width = readU16();
        height = readU16();
        byte[] serverPf = new byte[16];
        readFully(serverPf, 0, 16); // 服务端像素格式，忽略（下面用 SetPixelFormat 覆盖）
        long nameLen = readU32();
        if (nameLen > 0) {
            if (nameLen > 4096) throw new IOException("ServerInit 名称过长");
            byte[] name = new byte[(int) nameLen];
            readFully(name, 0, name.length);
        }
        validateSize(width, height);
        frame = new int[width * height];
        listener.onDesktopSize(width, height);

        // SetPixelFormat（20 字节：1 类型 + 3 填充 + 16 格式）
        byte[] spf = new byte[20];
        spf[0] = 0;
        System.arraycopy(PIXEL_FORMAT_32, 0, spf, 4, 16);
        writeFully(spf);

        sendSetEncodings();

        // 握手完成后先要一帧整屏，之后每收到一帧再续一帧增量
        requestUpdate(false);
    }

    private void vncAuth(String password) throws IOException {
        byte[] challenge = new byte[16];
        readFully(challenge, 0, 16);
        try {
            writeFully(VncDes.challengeResponse(password, challenge));
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("VNC 认证计算失败: " + e.getMessage(), e);
        }
    }

    private void sendSetEncodings() throws IOException {
        // 只声明能正确解码的编码。ZRLE 一旦声明，QEMU 就一定优先用，
        // 而它推来的 ZRLE 数据当前解码器处理不了，会直接断流成黑屏。
        int[] encs = {ENC_RAW, ENC_COPY_RECT, ENC_DESKTOP_SIZE};
        ByteBuffer bb = ByteBuffer.allocate(4 + encs.length * 4);
        bb.put((byte) 2);
        bb.put((byte) 0);
        bb.putShort((short) encs.length);
        for (int e : encs) bb.putInt(e);
        writeFully(bb.array());
    }

    private static void validateSize(int w, int h) throws IOException {
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384 || (long) w * h > 64L * 1024 * 1024) {
            throw new IOException("非法分辨率 " + w + "x" + h);
        }
    }

    public synchronized int getWidth() {
        return width;
    }

    public synchronized int getHeight() {
        return height;
    }

    // ------------------------------------------------------------------
    // 读循环
    // ------------------------------------------------------------------

    /** 读帧主循环；连接断开或被 {@link #close()} 后返回。 */
    public void run() {
        String error = null;
        try {
            while (!closed) {
                readServerMessage();
            }
        } catch (Exception e) {
            if (!closed) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                Log.w(TAG, "read loop stopped: " + e);
            }
        } finally {
            if (error != null && !closed) {
                listener.onError(error);
            }
        }
    }

    private void readServerMessage() throws IOException {
        int type = readU8();
        switch (type) {
            case 0:
                // FramebufferUpdate：偏移 + 填充 + 矩形数，我们看重的是两个 u16
                readU8();
                int numRects = readU16();
                readRects(numRects);
                // QEMU 只在收到请求时才推增量帧，这里续上下一帧的请求，
                // 否则画面会停在第一帧
                requestUpdate(true);
                break;
            case 1:
                readU8();
                readU16();
                skip(readU16() * 6L);
                break;
            case 2:
                break;
            case 3:
                readFully(io4, 0, 3);
                skip(readU32());
                break;
            case 150:
            case 248:
            case 255:
                skip(readU32());
                break;
            case 249: {
                // ServerFence：回 ClientFence，告诉服务端「当前增量已处理」
                skip(readU32());
                sendClientFence();
                break;
            }
            default:
                throw new IOException("未知的服务端消息类型: " + type);
        }
    }

    private void sendClientFence() throws IOException {
        ByteBuffer bb = ByteBuffer.allocate(1 + 3 + 8);
        bb.put((byte) 248);
        bb.put((byte) 0);
        bb.put((byte) 0);
        bb.put((byte) 0);
        bb.putInt(0);
        bb.putInt(0); // payload length = 0
        writeFully(bb.array());
    }

    private void readRects(int numRects) throws IOException {
        boolean changed = false;
        boolean sizeChanged = false;
        int[] fullRect = null;
        int[] singleRect = null;

        int w;
        int h;
        synchronized (this) {
            w = width;
            h = height;
        }

        for (int i = 0; i < numRects; i++) {
            int x = readU16();
            int y = readU16();
            int rw = readU16();
            int rh = readU16();
            int enc = read32s();

            if (numRects == 1) singleRect = new int[]{x, y, rw, rh};

            switch (enc) {
                case ENC_RAW:
                    readRaw(x, y, rw, rh);
                    changed = true;
                    break;
                case ENC_COPY_RECT: {
                    int sx = readU16();
                    int sy = readU16();
                    copyRect(sx, sy, x, y, rw, rh);
                    changed = true;
                    break;
                }
                case ENC_DESKTOP_SIZE:
                    // QEMU 用这个矩形宣告新分辨率，后续帧都按新尺寸
                    if (rw > 0 && rh > 0) {
                        validateSize(rw, rh);
                        synchronized (this) {
                            width = rw;
                            height = rh;
                            frame = new int[rw * rh];
                        }
                        sizeChanged = true;
                    }
                    break;
                case ENC_LAST_RECT:
                    changed = true;
                    break;
                default:
                    throw new IOException("不支持的编码: " + enc);
            }
        }

        if (sizeChanged) {
            listener.onDesktopSize(getWidth(), getHeight());
            // 新尺寸要重新要一整屏，否则会一直是黑的
            requestUpdate(false);
            return;
        }
        if (!changed) {
            return;
        }

        int[] snapshot;
        synchronized (this) {
            snapshot = frame;
            w = width;
            h = height;
        }
        if (snapshot.length != w * h) return;

        int[] rect;
        if (numRects == 1 && singleRect != null) {
            rect = clampRect(singleRect, w, h);
            if (rect == null) return;
        } else {
            rect = new int[]{0, 0, w, h};
        }
        listener.onFrame(snapshot, w, h, rect);
    }

    private static int[] clampRect(int[] r, int w, int h) {
        int x = Math.max(0, r[0]);
        int y = Math.max(0, r[1]);
        int rw = Math.min(r[2], w - x);
        int rh = Math.min(r[3], h - y);
        if (rw <= 0 || rh <= 0) return null;
        return new int[]{x, y, rw, rh};
    }

    private void readRaw(int x, int y, int w, int h) throws IOException {
        int[] px = frame;
        int fw = width;
        byte[] line = new byte[w * 4];
        for (int row = 0; row < h; row++) {
            readFully(line, 0, line.length);
            int dy = y + row;
            if (dy >= height || dy < 0) continue;
            int base = dy * fw + x;
            for (int col = 0; col < w; col++) {
                int dx = x + col;
                if (dx >= fw || dx < 0) continue;
                int o = col * 4;
                // 客户端要求的 32bpp 小端格式：像素值 R<<16|G<<8|B，
                // 按小端落盘后字节序是 B,G,R,X —— 高亮通道在最后，别当成 RGB 读。
                int b = line[o] & 0xFF;
                int g = line[o + 1] & 0xFF;
                int r = line[o + 2] & 0xFF;
                px[base + col] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
    }

    private void copyRect(int sx, int sy, int dx, int dy, int w, int h) {
        int[] px = frame;
        int fw = width;
        if (sx == dx && sy == dy) return;
        int[] tmp = new int[w * h];
        for (int row = 0; row < h; row++) {
            int syy = sy + row;
            for (int col = 0; col < w; col++) {
                int sxx = sx + col;
                tmp[row * w + col] = (sxx >= 0 && sxx < fw && syy >= 0 && syy < height)
                        ? px[syy * fw + sxx] : 0xFF000000;
            }
        }
        for (int row = 0; row < h; row++) {
            int dyy = dy + row;
            if (dyy < 0 || dyy >= height) continue;
            for (int col = 0; col < w; col++) {
                int dxx = dx + col;
                if (dxx < 0 || dxx >= fw) continue;
                px[dyy * fw + dxx] = tmp[row * w + col];
            }
        }
    }

    // ------------------------------------------------------------------
    // 客户端 -> 服务端
    // ------------------------------------------------------------------

    /** 请求一次帧缓冲更新。 */
    public void requestUpdate(boolean incremental) {
        int w;
        int h;
        synchronized (this) {
            if (closed || sock == null || width <= 0 || height <= 0) return;
            w = width;
            h = height;
        }
        ByteBuffer bb = ByteBuffer.allocate(10);
        bb.put((byte) 3);
        bb.put((byte) (incremental ? 1 : 0));
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) w);
        bb.putShort((short) h);
        try {
            writeFully(bb.array());
        } catch (IOException ignored) {
        }
    }

    public void sendPointer(int buttonMask, int x, int y) {
        ByteBuffer bb = ByteBuffer.allocate(6);
        bb.put((byte) 5);
        bb.put((byte) buttonMask);
        bb.putShort((short) x);
        bb.putShort((short) y);
        send(bb.array());
    }

    public void sendKey(int keysym, boolean down) {
        ByteBuffer bb = ByteBuffer.allocate(8);
        bb.put((byte) 4);
        bb.put((byte) (down ? 1 : 0));
        bb.putShort((short) 0);
        bb.putInt(keysym);
        send(bb.array());
    }

    private void send(byte[] data) {
        try {
            writeFully(data);
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 底层 IO
    // ------------------------------------------------------------------

    private void writeFully(byte[] data) throws IOException {
        OutputStream os = out;
        if (os == null) return;
        synchronized (writeLock) {
            os.write(data);
            os.flush();
        }
    }

    private void readFully(byte[] b, int off, int len) throws IOException {
        int n = 0;
        while (n < len) {
            int r = in.read(b, off + n, len - n);
            if (r < 0) throw new EOFException("服务端关闭了连接");
            n += r;
        }
    }

    private void skip(long len) throws IOException {
        byte[] buf = new byte[4096];
        long remain = len;
        while (remain > 0) {
            int chunk = (int) Math.min(buf.length, remain);
            readFully(buf, 0, chunk);
            remain -= chunk;
        }
    }

    private int readU8() throws IOException {
        int v = in.read();
        if (v < 0) throw new EOFException("服务端关闭了连接");
        return v;
    }

    private int readU16() throws IOException {
        return (readU8() << 8) | readU8();
    }

    private long readU32() throws IOException {
        long v = 0;
        for (int i = 0; i < 4; i++) v = (v << 8) | readU8();
        return v;
    }

    private int readU32s() throws IOException {
        return (int) readU32();
    }

    private int read32s() throws IOException {
        return (int) readU32();
    }

    private String readString() throws IOException {
        long len = readU32();
        if (len > 4096) throw new IOException("字符串过长");
        byte[] b = new byte[(int) len];
        readFully(b, 0, b.length);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static int parseVersion(String s, int from, int to) {
        try {
            return Integer.parseInt(s.substring(from, to).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    public void close() {
        closed = true;
        try {
            if (sock != null) sock.close();
        } catch (IOException ignored) {
        }
    }

    public boolean isClosed() {
        return closed;
    }

    // ------------------------------------------------------------------
    // 套接字抽象
    // ------------------------------------------------------------------

    private abstract static class BlockingSocket {
        abstract InputStream getInputStream();

        abstract OutputStream getOutputStream();

        abstract void close() throws IOException;
    }

    private static final class StreamPairSocket extends BlockingSocket {
        private final InputStream is;
        private final OutputStream os;
        private final Runnable onClose;

        StreamPairSocket(InputStream is, OutputStream os, Runnable onClose) {
            this.is = is;
            this.os = os;
            this.onClose = onClose;
        }

        @Override
        InputStream getInputStream() {
            return is;
        }

        @Override
        OutputStream getOutputStream() {
            return os;
        }

        @Override
        void close() {
            if (onClose != null) onClose.run();
        }
    }

    private static final class StreamSocket extends BlockingSocket {
        private final Socket s;

        StreamSocket(Socket s) {
            this.s = s;
        }

        @Override
        InputStream getInputStream() {
            try {
                return s.getInputStream();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        OutputStream getOutputStream() {
            try {
                return s.getOutputStream();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        void close() throws IOException {
            s.close();
        }
    }
}