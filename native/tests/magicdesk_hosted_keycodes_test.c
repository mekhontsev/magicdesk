#include <assert.h>
#include "../../hosted-runtime/src/main/cpp/android_keycodes.h"

int main(void) {
    assert(hosted_evdev_keycode(29, 0) == KEY_A);
    assert(hosted_evdev_keycode(66, 0) == KEY_ENTER);
    assert(hosted_evdev_keycode(67, 0) == KEY_BACKSPACE);
    assert(hosted_evdev_keycode(113, 0) == KEY_LEFTCTRL);
    assert(hosted_evdev_keycode(142, 0) == KEY_F12);
    // XKB aliases <MENU> to <COMP>; a real hardware scan code still wins.
    assert(hosted_evdev_keycode(82, 0) == KEY_COMPOSE);
    assert(hosted_evdev_keycode(82, KEY_MENU) == KEY_MENU);
    assert(hosted_evdev_keycode(86, 0) == KEY_STOPCD);
    assert(hosted_evdev_keycode(91, 0) == KEY_MICMUTE);
    assert(hosted_evdev_keycode(164, 0) == KEY_MUTE);
    assert(hosted_evdev_keycode(120, 0) == KEY_SYSRQ);
    assert(hosted_evdev_keycode(121, 0) == KEY_PAUSE);
    assert(hosted_evdev_keycode(317, 0) == KEY_EMOJI_PICKER);
    assert(hosted_evdev_keycode(337, 0) == KEY_F24);
    assert(hosted_evdev_keycode(338, 0) == 0);
    assert(hosted_evdev_keycode(29, KEY_Q) == KEY_Q);
    assert(hosted_evdev_keycode(29, KEY_MAX + 1) == KEY_A);
    assert(hosted_evdev_keycode(-1, 0) == 0);
    assert(hosted_evdev_keycode(304, 0) == 0);
    assert(hosted_evdev_keycode(0, 0) == 0);
    return 0;
}
