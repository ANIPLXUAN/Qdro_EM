package com.max2idea.android.limbo.socketvideo;

import android.view.KeyEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * Android {@link KeyEvent} → RFB keysym 的映射。
 *
 * <p>RFB 用的是 X11 keysym：可见字符直接等于 ASCII/Latin-1 码位，
 * 功能键落在 0xFFxx 段。这里覆盖「日常操作虚拟机够用」的一批，
 * 映射不到的返回 0，由调用方交给系统处理。
 */
public final class RfbKeys {

    private static final Map<Integer, Integer> SPECIAL = new HashMap<>();
    private static final Map<Character, Character> SHIFTED = new HashMap<>();

    static {
        SPECIAL.put(KeyEvent.KEYCODE_ENTER, 0xFF0D);        // Return
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_ENTER, 0xFF0D);
        SPECIAL.put(KeyEvent.KEYCODE_DEL, 0xFF08);          // BackSpace
        SPECIAL.put(KeyEvent.KEYCODE_FORWARD_DEL, 0xFFFF);  // Delete
        SPECIAL.put(KeyEvent.KEYCODE_TAB, 0xFF09);          // Tab
        SPECIAL.put(KeyEvent.KEYCODE_ESCAPE, 0xFF1B);
        SPECIAL.put(KeyEvent.KEYCODE_SPACE, 0x0020);

        SPECIAL.put(KeyEvent.KEYCODE_DPAD_LEFT, 0xFF51);
        SPECIAL.put(KeyEvent.KEYCODE_DPAD_UP, 0xFF52);
        SPECIAL.put(KeyEvent.KEYCODE_DPAD_RIGHT, 0xFF53);
        SPECIAL.put(KeyEvent.KEYCODE_DPAD_DOWN, 0xFF54);
        SPECIAL.put(KeyEvent.KEYCODE_MOVE_HOME, 0xFF50);
        SPECIAL.put(KeyEvent.KEYCODE_MOVE_END, 0xFF57);
        SPECIAL.put(KeyEvent.KEYCODE_PAGE_UP, 0xFF55);
        SPECIAL.put(KeyEvent.KEYCODE_PAGE_DOWN, 0xFF56);
        SPECIAL.put(KeyEvent.KEYCODE_INSERT, 0xFF63);

        SPECIAL.put(KeyEvent.KEYCODE_SHIFT_LEFT, 0xFFE1);
        SPECIAL.put(KeyEvent.KEYCODE_SHIFT_RIGHT, 0xFFE2);
        SPECIAL.put(KeyEvent.KEYCODE_CTRL_LEFT, 0xFFE3);
        SPECIAL.put(KeyEvent.KEYCODE_CTRL_RIGHT, 0xFFE4);
        SPECIAL.put(KeyEvent.KEYCODE_ALT_LEFT, 0xFFE9);
        SPECIAL.put(KeyEvent.KEYCODE_ALT_RIGHT, 0xFFEA);
        SPECIAL.put(KeyEvent.KEYCODE_META_LEFT, 0xFFEB);
        SPECIAL.put(KeyEvent.KEYCODE_META_RIGHT, 0xFFEC);

        SPECIAL.put(KeyEvent.KEYCODE_F1, 0xFFBE);
        SPECIAL.put(KeyEvent.KEYCODE_F2, 0xFFBF);
        SPECIAL.put(KeyEvent.KEYCODE_F3, 0xFFC0);
        SPECIAL.put(KeyEvent.KEYCODE_F4, 0xFFC1);
        SPECIAL.put(KeyEvent.KEYCODE_F5, 0xFFC2);
        SPECIAL.put(KeyEvent.KEYCODE_F6, 0xFFC3);
        SPECIAL.put(KeyEvent.KEYCODE_F7, 0xFFC4);
        SPECIAL.put(KeyEvent.KEYCODE_F8, 0xFFC5);
        SPECIAL.put(KeyEvent.KEYCODE_F9, 0xFFC6);
        SPECIAL.put(KeyEvent.KEYCODE_F10, 0xFFC7);
        SPECIAL.put(KeyEvent.KEYCODE_F11, 0xFFC8);
        SPECIAL.put(KeyEvent.KEYCODE_F12, 0xFFC9);

        SPECIAL.put(KeyEvent.KEYCODE_SYSRQ, 0xFF61);        // Print
        SPECIAL.put(KeyEvent.KEYCODE_BREAK, 0xFF6B);        // Pause/Break

        // 数字键盘
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_0, 0xFFB0);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_1, 0xFFB1);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_2, 0xFFB2);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_3, 0xFFB3);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_4, 0xFFB4);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_5, 0xFFB5);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_6, 0xFFB6);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_7, 0xFFB7);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_8, 0xFFB8);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_9, 0xFFB9);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_MULTIPLY, 0xFFAA);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_ADD, 0xFFAB);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 0xFFAD);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_DIVIDE, 0xFFAF);
        SPECIAL.put(KeyEvent.KEYCODE_NUMPAD_DOT, 0xFFAE);

        // Shift 之后的符号
        SHIFTED.put('1', '!');
        SHIFTED.put('2', '@');
        SHIFTED.put('3', '#');
        SHIFTED.put('4', '$');
        SHIFTED.put('5', '%');
        SHIFTED.put('6', '^');
        SHIFTED.put('7', '&');
        SHIFTED.put('8', '*');
        SHIFTED.put('9', '(');
        SHIFTED.put('0', ')');
        SHIFTED.put('-', '_');
        SHIFTED.put('=', '+');
        SHIFTED.put('[', '{');
        SHIFTED.put(']', '}');
        SHIFTED.put('\\', '|');
        SHIFTED.put(';', ':');
        SHIFTED.put('\'', '"');
        SHIFTED.put(',', '<');
        SHIFTED.put('.', '>');
        SHIFTED.put('/', '?');
        SHIFTED.put('`', '~');
    }

    private RfbKeys() {
    }

    /**
     * 把 KeyEvent 映射成 keysym，映射不到返回 0。
     */
    public static int toKeySym(KeyEvent e) {
        Integer special = SPECIAL.get(e.getKeyCode());
        if (special != null) return special;

        int unicode = e.getUnicodeChar();
        if (unicode == 0) unicode = e.getUnicodeChar(e.getMetaState());

        if (unicode != 0) {
            char c = (char) unicode;
            boolean shifted = (e.getMetaState() & KeyEvent.META_SHIFT_ON) != 0;
            if (shifted) {
                Character alt = SHIFTED.get(c);
                if (alt != null) return alt;
            }
            // RFB keysym 与 ASCII/Latin-1 一一对应
            return unicode & 0xFFFF;
        }

        // 退而求其次：用 keyCode 反推字母/数字
        int keyCode = e.getKeyCode();
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
            char c = (char) ('a' + (keyCode - KeyEvent.KEYCODE_A));
            boolean shifted = (e.getMetaState() & KeyEvent.META_SHIFT_ON) != 0;
            return shifted ? Character.toUpperCase(c) : c;
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return '0' + (keyCode - KeyEvent.KEYCODE_0);
        }
        return 0;
    }
}
