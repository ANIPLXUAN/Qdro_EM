package com.max2idea.android.limbo.socketvideo;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.machine.Dispatcher;
import com.max2idea.android.limbo.machine.MachineAction;
import com.max2idea.android.limbo.machine.MachineController;
import com.max2idea.android.limbo.main.LimboSettingsManager;

/**
 * 「套接字」显示模式的内置视频输出界面。
 *
 * <p>QEMU 以 {@code -vnc unix:<cache>/vnc.sock,server=on,wait=off} 启动后，
 * 本界面自己起一个 {@link RfbClient} 连这条 Unix 域套接字，拉取帧缓冲、
 * 渲染到 {@link SocketVideoView}，再把触摸/按键通过 RFB 事件写回 QEMU。
 *
 * <p>和 SDL 模式的区别：画面不走 SDL 窗口，而是走 QEMU 的 VNC 帧缓冲，
 * 所以界面本身完全受 App 控制（可叠加工具栏、状态提示），不再需要为了
 * 「在 App 里看见画面」而额外装一个外部 VNC 客户端。
 */
public class SocketVideoActivity extends AppCompatActivity {

    private static final String TAG = "SocketVideoActivity";

    /** 启动方式：true = 本界面负责拉起虚拟机；false = 机器已经在跑，只负责显示。 */
    public static final String EXTRA_START_VM = "socket_video_start_vm";

    /** 连接失败/断开后的重连间隔，QEMU 还没创建套接字时用得上。 */
    private static final int[] RETRY_DELAYS_MS = {200, 500, 1000, 1500, 2000, 3000, 3000};

    private final Handler ui = new Handler(Looper.getMainLooper());

    private SocketVideoView videoView;
    private TextView statusView;

    private volatile RfbClient client;
    private Thread readThread;
    private volatile boolean destroyed;

    private int retryIndex;
    private String lastError;

    /** 收到的帧数，只用来判断「一帧都没来过」这种情况。 */
    private int frameCount;

    /** 只有首次连接或恢复时才会重新拉起虚拟机。 */
    private boolean machineStarted;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        videoView = new SocketVideoView(this);
        videoView.setListener(new SocketVideoView.Listener() {
            @Override
            public void onPointer(int buttonMask, int x, int y) {
                RfbClient c = client;
                if (c != null) c.sendPointer(buttonMask, x, y);
            }

            @Override
            public void onKey(int keysym, boolean down) {
                RfbClient c = client;
                if (c != null) c.sendKey(keysym, down);
            }
        });
        root.addView(videoView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        statusView = new TextView(this);
        statusView.setTextColor(0xFFD5DAE4);
        statusView.setTextSize(13);
        statusView.setPadding(dp(12), dp(8), dp(12), dp(8));
        // 给个半透明深色底，保证不管底下是黑屏还是亮画面都读得清
        statusView.setBackgroundColor(0xCC000000);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        slp.topMargin = dp(10);
        slp.leftMargin = dp(10);
        root.addView(statusView, slp);

        setContentView(root);
        Log.i(TAG, "SocketVideoActivity created, socket=" + SocketVideoParams.socketPath());

        boolean startVm = getIntent().getBooleanExtra(EXTRA_START_VM, false);
        if (startVm) {
            machineStarted = true;
            // 先让界面显示出来，再通知控制器启动 QEMU
            videoView.requestFocus();
            ui.post(this::startMachine);
        }

        setStatus(getString(R.string.socketVideoConnecting));
        connectLoop();
    }

    private void startMachine() {
        try {
            Log.i(TAG, "requesting VM start via Dispatcher");
            // 走和配置界面同一条路：Dispatcher 收到 START_VM 后调 MachineController.startvm()
            Dispatcher.getInstance().onAction(MachineAction.START_VM, null);
        } catch (Throwable t) {
            // 控制器还没初始化时不要崩，等重连时再试
            Log.w(TAG, "startMachine failed: " + t);
            setStatus(getString(R.string.socketVideoStartFailed) + "\n" + t);
        }
    }

    // ------------------------------------------------------------------
    // 连接
    // ------------------------------------------------------------------

    private void connectLoop() {
        if (destroyed) return;

        final int generation = ++connectGeneration;
        readThread = new Thread(() -> {
            RfbClient c = connectOnce();
            if (destroyed || generation != connectGeneration) {
                if (c != null) c.close();
                return;
            }
            if (c == null) {
                ui.post(this::scheduleRetry);
                return;
            }
            client = c;
            retryIndex = 0;
            c.run(); // 阻塞到连接断开
            if (destroyed) return;
            client = null;
            ui.post(() -> {
                setStatus(getString(R.string.socketVideoDisconnected));
                scheduleRetry();
            });
        }, "socket-video-reader");
        readThread.start();
    }

    /** 每次重连递增，旧线程发现代次过期会自行退出，避免多个读线程抢同一个套接字。 */
    private int connectGeneration;

    @Nullable
    private RfbClient connectOnce() {
        String password = LimboSettingsManager.getVNCEnablePassword(this)
                ? LimboSettingsManager.getVNCPass(this) : null;

        RfbClient c = new RfbClient(new RfbClient.RfbListener() {
            @Override
            public void onFrame(int[] argb, int width, int height, int[] rect) {
                if (destroyed) return;
                if (frameCount++ == 0) {
                    Log.i(TAG, "first frame " + width + "x" + height
                            + " rect=" + rect[2] + "x" + rect[3] + "@" + rect[0] + "," + rect[1]);
                }
                ui.post(() -> {
                    if (destroyed) return;
                    videoView.submitFrame(argb, width, height, rect);
                    hideStatusAfterFirstFrame();
                });
            }

            @Override
            public void onDesktopSize(int width, int height) {
                if (destroyed) return;
                Log.i(TAG, "desktop size " + width + "x" + height);
                ui.post(() -> {
                    if (destroyed) return;
                    videoView.onDesktopSize(width, height);
                    setStatus(getString(R.string.socketVideoResize, width, height));
                    hideStatusDelayed();
                });
            }

            @Override
            public void onStatus(String message) {
                if (destroyed) return;
                ui.post(() -> setStatus(message));
            }

            @Override
            public void onError(String message) {
                lastError = message;
                Log.w(TAG, "rfb error: " + message);
            }
        });

        try {
            Log.i(TAG, "connecting to " + SocketVideoParams.socketPath());
            c.connectUnix(SocketVideoParams.socketFile(), password);
            Log.i(TAG, "handshake done");
            return c;
        } catch (Throwable t) {
            lastError = t.getMessage() == null ? t.toString() : t.getMessage();
            Log.w(TAG, "connect failed: " + lastError);
            c.close();
            return null;
        }
    }

    private void scheduleRetry() {
        if (destroyed) return;
        int delay = RETRY_DELAYS_MS[Math.min(retryIndex, RETRY_DELAYS_MS.length - 1)];
        retryIndex++;
        if (retryIndex == RETRY_DELAYS_MS.length + 1 && machineStarted) {
            // 重试这么多次还没连上，说明虚拟机可能没起来，兜底再催一次
            startMachine();
        }
        if (lastError != null) {
            setStatus(getString(R.string.socketVideoWaiting) + "\n" + lastError);
        } else {
            setStatus(getString(R.string.socketVideoWaiting));
        }
        final int token = ++retryToken;
        ui.postDelayed(() -> {
            if (!destroyed && token == retryToken) connectLoop();
        }, delay);
    }

    /** 只让最后一次挂起的重试生效，避免断线抖动堆出一串重连。 */
    private int retryToken;

    private void setStatus(String text) {
        if (destroyed || statusView == null) return;
        statusView.setText(text);
        statusView.setVisibility(View.VISIBLE);
    }

    private boolean firstFrameReceived;

    /**
     * 收到第一帧后延时隐藏状态条。
     *
     * <p>但只有「画面确实有内容」时才隐藏：如果 QEMU 推来的是全黑帧，
     * 把提示藏掉就真的成了一块纯黑屏，用户无从判断是卡住了还是本来就黑。
     */
    private void hideStatusAfterFirstFrame() {
        if (firstFrameReceived) return;
        firstFrameReceived = true;
        ui.postDelayed(() -> {
            if (destroyed) return;
            if (hasNonBlackContent()) {
                statusView.setVisibility(View.GONE);
            } else {
                setStatus(getString(R.string.socketVideoBlackFrame));
            }
        }, 1200);
    }

    private void hideStatusDelayed() {
        ui.postDelayed(() -> {
            if (!destroyed && firstFrameReceived && hasNonBlackContent()) {
                statusView.setVisibility(View.GONE);
            }
        }, 1500);
    }

    /** 当前画面里是否有非黑像素。 */
    private boolean hasNonBlackContent() {
        try {
            return videoView != null && videoView.hasNonBlackContent();
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // 键盘
    // ------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        RfbClient c = client;
        if (c == null) return super.dispatchKeyEvent(event);

        // 组合键优先：Ctrl+Alt+Backspace 释放鼠标/走系统返回
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.hasModifiers(KeyEvent.META_CTRL_ON)) {
            return super.dispatchKeyEvent(event);
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN
                || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP) {
            return super.dispatchKeyEvent(event);
        }

        int keysym = RfbKeys.toKeySym(event);
        if (keysym == 0) return super.dispatchKeyEvent(event);

        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            c.sendKey(keysym, true);
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            c.sendKey(keysym, false);
        }
        return true;
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    @Override
    public void onBackPressed() {
        // 先断开显示，机器交给 Activity 后台的 MachineService 继续跑
        closeClient();
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        closeClient();
        ui.removeCallbacksAndMessages(null);
        if (videoView != null) videoView.release();
        super.onDestroy();
    }

    private void closeClient() {
        RfbClient c = client;
        client = null;
        if (c != null) c.close();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** 从其它界面拉起「套接字视频输出」界面。 */
    public static void launch(Context context, boolean startVm) {
        Intent intent = new Intent(context, SocketVideoActivity.class);
        intent.putExtra(EXTRA_START_VM, startVm);
        if (!(context instanceof android.app.Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    /** 本界面是否已在运行（用于避免重复拉起）。 */
    public static boolean isRunning() {
        return sRunning;
    }

    private static volatile boolean sRunning;

    @Override
    protected void onStart() {
        super.onStart();
        sRunning = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // 保持输入法/键盘焦点在画面视图上
            if (videoView != null) videoView.requestFocus();
        }
    }

    @Override
    protected void onStop() {
        sRunning = false;
        super.onStop();
    }
}
