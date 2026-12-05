package com.max2idea.android.limbo.socketvideo;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Unix 域套接字连接的工具。
 *
 * <p>用 {@link android.net.LocalSocket} 的 {@code FILESYSTEM} 命名空间去连
 * QEMU 用 {@code -vnc unix:<绝对路径>} bind 出来的套接字文件。
 *
 * <p>为什么不用 {@code java.net.StandardProtocolFamily.UNIX}：
 * 那套 API 要到 Android 14 / API 34 才开放，而且本项目 compileSdk 是 29，
 * 老系统上根本不存在。{@code LocalSocket} 是 Android 从 API 1 就有的，
 * 且 {@code FILESYSTEM} 命名空间就是标准 AF_UNIX 文件套接字，正好对上 QEMU 的行为。
 */
final class UnixSockets {

    private static final String TAG = "UnixSockets";

    private UnixSockets() {
    }

    /** LocalSocket 在所有支持的 Android 版本上都可用，不需要探测。 */
    static boolean isAvailable() {
        return true;
    }

    /**
     * 连接文件系统命名空间下的 Unix 域套接字。
     *
     * @param file QEMU bind 出来的套接字文件（绝对路径）
     * @return 已连接的连接对象
     */
    static UnixSocketConnection connect(File file) throws IOException {
        LocalSocket socket = new LocalSocket();
        try {
            LocalSocketAddress address = new LocalSocketAddress(
                    file.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM);
            socket.connect(address);
            Log.d(TAG, "connected to unix socket: " + file.getAbsolutePath());
            return new UnixSocketConnection(socket);
        } catch (IOException e) {
            closeQuietly(socket);
            throw e;
        } catch (RuntimeException e) {
            closeQuietly(socket);
            throw new IOException("连接 Unix 套接字失败: " + file, e);
        }
    }

    private static void closeQuietly(LocalSocket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    /** 把已连接的 LocalSocket 包成流。 */
    static final class UnixSocketConnection {
        private final LocalSocket socket;
        private final InputStream in;
        private final OutputStream out;

        UnixSocketConnection(LocalSocket socket) throws IOException {
            this.socket = socket;
            this.in = socket.getInputStream();
            this.out = socket.getOutputStream();
        }

        InputStream getInputStream() {
            return in;
        }

        OutputStream getOutputStream() {
            return out;
        }

        void close() {
            closeQuietly(socket);
        }
    }

    /**
     * 极少数情况下用户手动指定了 TCP 回环地址（调试用）时才走这里。
     */
    static Socket connectTcpLoopback(int port) throws IOException {
        Socket s = new Socket();
        s.setTcpNoDelay(true);
        s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
        return s;
    }
}
