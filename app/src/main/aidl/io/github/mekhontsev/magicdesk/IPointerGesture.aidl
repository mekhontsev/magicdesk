package io.github.mekhontsev.magicdesk;

/** One device, button and down time. Closing the owner cancels an unfinished gesture. */
interface IPointerGesture {
    void press(int x, int y);
    void move(int x, int y);
    void finish(boolean cancel);
}
