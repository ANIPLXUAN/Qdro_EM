package com.max2idea.android.limbo.socketvideo;

import com.max2idea.android.limbo.main.LimboApplication;

import java.io.File;

/**
 * 「套接字」视频输出模式的共享约定。
 *
 * <p>这里只放 QEMU 启动参数和内置播放界面必须一致的几个常量/路径：
 * QEMU 端用 {@link #qemuVncSocketArg(boolean)} 生成
 * {@code -vnc unix:<path>,server=on,wait=off} 参数，
 * 内置界面用 {@link #socketFile()} 通过 LocalSocket 连同一个套接字文件。
 * 两端任何一处改了文件名，都要改这里，避免两边对不上。
 */
public final class SocketVideoParams {

    /** 显示模式下拉里的字符串，同时也是 Machine 里 UI 字段的持久化值。 */
    public static final String UI_VALUE = "SOCKET";

    /** Unix 域套接字文件名。放在 cache 目录，和 QMP / Monitor 套接字同一层。 */
    public static final String SOCKET_FILE_NAME = "vnc.sock";

    /**
     * QEMU 允许宿主侧直接连进来的套接字路径（不带 {@code unix:} 前缀）。
     * 实际监听由 QEMU 进程创建，这里只是先算出路径。
     */
    public static String socketPath() {
        return LimboApplication.getInstance().getCacheDir() + "/" + SOCKET_FILE_NAME;
    }

    /**
     * 内置播放界面要连接的套接字文件。
     *
     * <p>QEMU 用的是绝对路径 {@code /data/.../cache/vnc.sock}，
     * 两侧都在同一个 App 进程里，所以 Filesystem 命名空间直连绝对路径即可。
     */
    public static File socketFile() {
        return new File(socketPath());
    }

    /**
     * 生成 QEMU 的 {@code -vnc} 参数值。
     *
     * <p>只输出裸路径 {@code unix:<path>}，<b>不追加任何 {@code ,} 后缀</b>。
     *
     * <p>原因：这套 QEMU 11.1.1 的 VNC 解析分支不认监听器选项。
     * 实测 {@code ,server} 和 {@code ,server=on,wait=off} 都会直接报
     * {@code Invalid parameter 'server'} 然后拒绝启动，只有裸路径能过。
     * 裸路径本身就等价于「监听模式」，所以 server / nowait 这两个后缀本来就多余。
     *
     * <p>{@code withPassword} 参数保留但<b>不在此处使用</b>：既然不能追加
     * {@code password=on}，密码只能走 QMP 的 {@code change vnc password} 在
     * 启动后再下发（见 VMExecutor 里已有的 changeVncPass 流程）。
     * 连不上密码当没设，避免客户端与 QEMU 两边能力不一致导致握手卡死。
     */
    public static String qemuVncSocketArg(boolean withPassword) {
        return "unix:" + socketPath();
    }

    /** 始终走 Unix 域套接字（LocalSocket 所有 Android 版本都支持）。 */
    public static boolean isUnixMode() {
        return true;
    }

    /** 启动前清掉上一台机器残留的套接字文件，避免 QEMU bind 失败。 */
    public static void deleteStaleSocket() {
        try {
            File f = socketFile();
            if (f.exists() && !f.delete()) {
                f.deleteOnExit();
            }
        } catch (Throwable ignored) {
        }
    }

    private SocketVideoParams() {
    }
}
