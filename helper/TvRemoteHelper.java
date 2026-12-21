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
                    int code = Integer.parseInt(line.substring(2).trim());
                    long now = SystemClock.uptimeMillis();
                    KeyEvent down = new KeyEvent(
                            now, now, KeyEvent.ACTION_DOWN, code, 0,
                            0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                            InputDevice.SOURCE_KEYBOARD
                    );
                    KeyEvent up = new KeyEvent(
                            now, now, KeyEvent.ACTION_UP, code, 0,
                            0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                            InputDevice.SOURCE_KEYBOARD
                    );
                    injectInputEvent.invoke(im, down, 0);
                    injectInputEvent.invoke(im, up, 0);
                } catch (Throwable t) {
                    System.err.println("ERR_KEY:" + t.getMessage());
                }
            } else if (line.startsWith("L ")) {
                try {
                    int code = Integer.parseInt(line.substring(2).trim());
                    long downTime = SystemClock.uptimeMillis();
                    KeyEvent down = new KeyEvent(
                            downTime, downTime, KeyEvent.ACTION_DOWN, code, 0,
                            0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                            InputDevice.SOURCE_KEYBOARD
                    );
                    injectInputEvent.invoke(im, down, 0);
                    Thread.sleep(600);
                    long repeatTime = SystemClock.uptimeMillis();
                    KeyEvent longDown = new KeyEvent(
                            downTime, repeatTime, KeyEvent.ACTION_DOWN, code, 1,
                            0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_LONG_PRESS,
                            InputDevice.SOURCE_KEYBOARD
                    );
                    injectInputEvent.invoke(im, longDown, 0);
                    Thread.sleep(150);
                    long upTime = SystemClock.uptimeMillis();
                    KeyEvent up = new KeyEvent(
                            downTime, upTime, KeyEvent.ACTION_UP, code, 0,
                            0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                            InputDevice.SOURCE_KEYBOARD
                    );
                    injectInputEvent.invoke(im, up, 0);
                } catch (Throwable t) {
                    System.err.println("ERR_LONG:" + t.getMessage());
                }
            } else if (line.startsWith("X ")) {
                String cmd = line.substring(2);
                try {
                    Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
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
