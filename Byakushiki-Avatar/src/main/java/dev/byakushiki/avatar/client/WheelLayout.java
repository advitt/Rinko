package dev.byakushiki.avatar.client;

/** The atlas and springs use the same local units, independent of Minecraft GUI scale. */
record WheelLayout(float centerX, float centerY, float scale) {
    static WheelLayout fit(int width,int height) {
        // Preserve the original 40% bottom anchor. Leave room for the widest
        // caption beside the fan on narrow screens, without shrinking on ultrawide.
        float scale=Math.min(height*.4f/343f,width/1100f);
        return new WheelLayout(width*.5f,height-343*scale,scale);
    }

    // The label keeps its own compact scale even when the hit targets grow.
    static float captionScale(int width,int height) {
        return Math.min(height*.31f/343f,width/1320f);
    }

    float localX(double x) { return (float)((x-centerX)/scale); }
    float localY(double y) { return (float)((y-centerY)/scale); }

    float captionX(float target,float halfWidth) {
        float limit=Math.max(0,centerX/scale-halfWidth-6);
        return Math.clamp(target,-limit,limit);
    }
}
