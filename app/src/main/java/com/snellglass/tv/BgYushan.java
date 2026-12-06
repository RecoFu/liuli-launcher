package com.snellglass.tv;

/** 玉山星軌（尚未移植）：先畫純黑。 */
final class BgYushan {
    private final Backdrop b;

    BgYushan(Backdrop b) {
        this.b = b;
    }

    void build() {
        b.clear(new float[]{0f, 0f, 0f});
    }
}
