import android.hardware.input.InputManager;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

public class TvRemoteHelper {
    private static void injectKey(InputManager im, Method inject, int action, long downTime, long eventTime, int code, int repeat, int flags) throws Exception {
        KeyEvent ev = new KeyEvent(
                downTime, eventTime, action, code, repeat,
                0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags,
                InputDevice.SOURCE_KEYBOARD
        );
        inject.invoke(im, ev, 0);
    }

    private static void tapKey(InputManager im, Method inject, int code) throws Exception {
        long now = SystemClock.uptimeMillis();
        injectKey(im, inject, KeyEvent.ACTION_DOWN, now, now, code, 0, 0);
        injectKey(im, inject, KeyEvent.ACTION_UP, now, now, code, 0, 0);
    }

    private static void longPressKey(InputManager im, Method inject, int code) throws Exception {
        long downTime = SystemClock.uptimeMillis();
        injectKey(im, inject, KeyEvent.ACTION_DOWN, downTime, downTime, code, 0, 0);
        Thread.sleep(650);
        injectKey(im, inject, KeyEvent.ACTION_DOWN, downTime, SystemClock.uptimeMillis(), code, 1, KeyEvent.FLAG_LONG_PRESS);
        Thread.sleep(150);
        injectKey(im, inject, KeyEvent.ACTION_UP, downTime, SystemClock.uptimeMillis(), code, 0, 0);
    }

    public static void main(String[] args) throws Exception {
        Method getInstance = InputManager.class.getMethod("getInstance");
        InputManager im = (InputManager) getInstance.invoke(null);
        Method injectInputEvent = InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class);

        System.out.println("READY");
        System.out.flush();

        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;

            if (line.startsWith("K ")) {
                try {
                    tapKey(im, injectInputEvent, Integer.parseInt(line.substring(2).trim()));
                } catch (Throwable t) {
                    System.err.println("ERR_KEY:" + t.getMessage());
                }
            } else if (line.startsWith("L ")) {
                try {
                    longPressKey(im, injectInputEvent, Integer.parseInt(line.substring(2).trim()));
                } catch (Throwable t) {
                    System.err.println("ERR_LONG:" + t.getMessage());
                }
            } else if (line.equals("POWEROFF")) {
                try {
                    // Return to HOME first so video/fullscreen apps don't steal focus
                    // or delay the native shutdown dialog.
                    tapKey(im, injectInputEvent, 3);
                    Thread.sleep(1000);
                    longPressKey(im, injectInputEvent, 26);
                    Thread.sleep(1800);
                    tapKey(im, injectInputEvent, 23);
                } catch (Throwable t) {
                    System.err.println("ERR_POWEROFF:" + t.getMessage());
                }
            } else if (line.startsWith("X ")) {
                try {
                    Runtime.getRuntime().exec(new String[]{"sh", "-c", line.substring(2)});
                } catch (Throwable t) {
                    System.err.println("ERR_EXEC:" + t.getMessage());
                }
            } else if (line.equals("PING")) {
                System.out.println("PONG");
                System.out.flush();
            }
        }
    }
}
