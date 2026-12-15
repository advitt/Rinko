package dev.byakushiki.avatar.client;

/** Contact in head radii. All times are seconds, joint angles are degrees. */
public final class PetMotion {
    private static final class Axis {
        float position,velocity;
        void spring(float target,float frequency,float damping,float h) {
            velocity+=(frequency*frequency*(target-position)-2*damping*frequency*velocity)*h;
            position+=velocity*h;
        }
    }
    private final Axis palm=new Axis(),depth=new Axis(),bend=new Axis(),turn=new Axis(),
            lean=new Axis(),compression=new Axis(),locks=new Axis();
    private float aimX,aimZ,time,release=-1,camAtRelease,handAtRelease,travel;
    float camera,reach,speed,irritation,comfort;
    boolean rejected;

    private static float smooth(float t) {
        t=Math.clamp(t,0f,1f);
        return t*t*t*(10+t*(-15+6*t));
    }
    boolean leaving() { return release>=0; }
    boolean done() { return release>=.84f; }
    boolean touching() { return reach>.985f && !leaving(); }
    void leave() {
        if (leaving()) return;
        release=0;
        camAtRelease=camera;
        handAtRelease=reach;
    }
    float x() { return palm.position; }
    float z() { return depth.position; }
    public float pitch() { return bend.position; }
    public float yaw() { return turn.position; }
    public float roll() { return lean.position; }
    public float drop() { return compression.position; }
    float hair() { return locks.position; }
    boolean sound() {
        if (travel<1.25f || !touching() || irritation>.28f) return false;
        travel=0;
        return true;
    }

    void advance(float dt,float dx,float dz) {
        dt=Math.clamp(dt,0f,.075f);
        if (dt==0) return;
        if (leaving()) {
            release+=dt;
            reach=handAtRelease*(1-smooth(release/(rejected?.29f:.49f)));
            camera=camAtRelease*(1-smooth((release-.12f)/.72f));
        } else {
            time+=dt;
            camera=smooth(time/.72f);
            reach=smooth((time-.38f)/.64f);
        }
        // Ignore mouse travel while the camera settles. No stored impulse at touchdown.
        if (touching()) {
            aimX=Math.clamp(aimX+dx,-.88f,.88f);
            aimZ=Math.clamp(aimZ+dz,-.57f,.65f);
        }
        int count=(int)Math.ceil(dt*240);
        float h=dt/count;
        for (int i=0;i<count;i++) {
            palm.spring(aimX,29,.92f,h);
            depth.spring(aimZ,25,.95f,h);
            float contact=smooth((reach-.955f)/.045f);
            float v=contact*(float)Math.hypot(palm.velocity,depth.velocity);
            speed+=(Math.min(v,13)-speed)*(1-(float)Math.exp(-h*9));
            travel+=v*h;
            float rough=smooth((speed-3.7f)/3.6f);
            irritation=Math.clamp(irritation+h*(rough*1.04f-.36f),0f,1f);
            float calm=contact*smooth(speed/.9f)*(1-rough);
            comfort+=(calm-comfort)*h*(calm>comfort?2.4f:.88f);
            float pressure=contact*(.48f+.19f*depth.position+.26f*comfort+.23f*rough);
            float drag=Math.clamp(palm.velocity*.16f,-1f,1f)*contact;
            float pull=rejected?smooth(1-release/.67f):0;
            compression.spring(.047f*pressure+.028f*pull,16,.89f,h);
            bend.spring(6*pressure+3*contact*depth.position-10*pull,12,.84f,h);
            turn.spring(6*contact*palm.position+3*drag+14*pull,9,.85f,h);
            lean.spring(-3*contact*palm.position-3.2f*drag,11,.8f,h);
            locks.spring(-lean.velocity*.09f-turn.velocity*.04f,14,.62f,h);
        }
        if (!leaving() && irritation>=1) { rejected=true; leave(); }
    }
}
