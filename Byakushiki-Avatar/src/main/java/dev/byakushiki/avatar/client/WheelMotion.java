package dev.byakushiki.avatar.client;

/** Design coordinates are relative to the centre of the fan. */
final class WheelMotion {
    static final class Spring {
        float value, velocity;
        Spring(float start) { value=start; }
        float step(float goal, float dt, float damping) {
            int steps=Math.max(1,(int)Math.ceil(dt*180));
            float h=dt/steps;
            for (int i=0;i<steps;i++) {
                velocity+=((goal-value)*576-48*damping*velocity)*h;
                value+=velocity*h;
            }
            return value;
        }
    }

    final Spring[] sectors={new Spring(0),new Spring(0),new Spring(0),new Spring(0)};
    final Spring x=new Spring(0), y=new Spring(225), width=new Spring(160);
    final Spring open=new Spring(0), opacity=new Spring(0);
    int active=-1, label=-1;
    float tipY=225;

    static double angle(int i) { return Math.toRadians(165-50*i); }

    int hit(double dx,double dy) {
        double angle=Math.toDegrees(Math.atan2(dy,dx));
        if (angle< -90) angle+=360;
        int i=Math.clamp((int)((190-angle)/50),0,3);
        double radius=Math.hypot(dx,dy);
        if (radius<51 || radius>178+17*sectors[i].value || angle< -9 || angle>189) return -1;
        if (active>=0 && Math.abs(angle-(165-50*active))<=27) return active;
        return i;
    }

    void update(int next,float dx,float dy,float labelWidth,float dt) {
        active=next;
        dt=Math.clamp(dt,0f,.05f);
        open.step(1,dt,.68f);
        for (int i=0;i<4;i++) sectors[i].step(i==active?1:0,dt,.66f);
        opacity.step(active<0?0:1,dt,.91f);
        if (active<0) return;
        boolean outer=active==0 || active==3;
        float offset=outer?22:29;
        float tx=(active<2?-1:1)*(outer?Math.max(320,220+labelWidth*.5f):76)
                +Math.clamp((dx-(float)Math.cos(angle(active))*124)*.58f,-offset,offset);
        float ty=outer?Math.clamp(56+(dy-32)*.78f,11f,115f):Math.clamp(225+(dy-112)*.2f,220f,232f);
        if (label<0 || opacity.value<.01f) {
            x.value=tx; y.value=ty; width.value=labelWidth;
            x.velocity=y.velocity=width.velocity=0;
        }
        label=active;
        x.step(tx,dt,.84f);
        y.step(ty,dt,.84f);
        width.step(labelWidth,dt,.78f);
        // Keep the label below the face, even crossing from left to right in one frame.
        float side=Math.clamp((Math.abs(x.value)-190)/100,0f,1f);
        tipY=Math.clamp(Math.max(y.value,219-215*side*side),7f,232f);
    }
}
