package dev.byakushiki.avatar.client;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.util.ArrayList;

/** Clip animated head faces to the footprint of the player's palm, in blocks. */
final class HairSurface {
    private final ArrayList<Vector3f> points=new ArrayList<>();
    private final Vector3f[] a=polygon(), b=polygon();
    private int size;
    private float offset,velocity;
    private static final int COLS=9, ROWS=10;
    private final float[] patch=new float[COLS*ROWS];
    private final Matrix4f palm=new Matrix4f();
    private final Vector3f origin=new Vector3f(), point=new Vector3f();
    private float width, slope, plane;
    private boolean pressing;

    private static Vector3f[] polygon() {
        var p=new Vector3f[8]; // triangle plus at most one vertex per clipping plane
        for (int i=0;i<p.length;i++) p[i]=new Vector3f();
        return p;
    }

    void clear() { size=0; }
    void vertex(Matrix4f transform,float x,float y,float z) {
        if (size>=16384) return;
        if (points.size()==size) points.add(new Vector3f());
        transform.transformPosition(x,y,z,points.get(size++));
    }

    private static int clip(Vector3f[] src,int n,Vector3f[] dst,int axis,float edge,float sign) {
        if (n==0) return 0;
        int count=0;
        var prev=src[n-1];
        float d0=(prev.get(axis)-edge)*sign;
        for (int i=0;i<n;i++) {
            var next=src[i];
            float d1=(next.get(axis)-edge)*sign;
            if ((d0<0 && d1>0) || (d0>0 && d1<0))
                dst[count++].set(prev).lerp(next,d0/(d0-d1));
            if (d1>=0) dst[count++].set(next);
            prev=next;
            d0=d1;
        }
        return count;
    }

    // Local +Z points from the fingertips towards the shoulder.
    float support(Matrix4f inverse,Vector3f crown,float x,float z,float yaw,float halfWidth,float slope) {
        float highest=Float.NEGATIVE_INFINITY;
        var local=new Matrix4f().rotateY(-yaw).mul(inverse);
        var origin=new Vector3f(x,0,z).rotateY(-yaw);
        for (int i=0;i+3<size;i+=4) {
            for (int j=1;j<=2;j++) {
                a[0].set(points.get(i)).sub(crown);
                a[1].set(points.get(i+j)).sub(crown);
                a[2].set(points.get(i+j+1)).sub(crown);
                for (int k=0;k<3;k++) local.transformDirection(a[k]).sub(origin);
                float area=(a[1].x-a[0].x)*(a[2].z-a[0].z)-(a[1].z-a[0].z)*(a[2].x-a[0].x);
                if (Math.abs(area)<1e-7f) continue;
                int n=clip(a,3,b,0,-halfWidth,1);
                n=clip(b,n,a,0,halfWidth,-1);
                n=clip(a,n,b,2,0,1);
                n=clip(b,n,a,2,.43f,-1);
                for (int k=0;k<n;k++) {
                    var p=a[k];
                    // The nominal crown is pivot + 8 model pixels. Short heads
                    // (including Aria) can lie entirely below that reference.
                    if (p.y>=-.24f && p.y<=.24f)
                        highest=Math.max(highest,p.y+slope*p.z);
                }
            }
        }
        return highest;
    }

    // Sample the upper envelope once per patch cell. Duplicate render passes, a
    // triangulated mesh and a single quad should exert the same pressure.
    float cushion(Matrix4f inverse,Vector3f crown,float x,float z,float yaw,float halfWidth,float tilt,
                  float skull,float dt) {
        palm.rotationY(-yaw).mul(inverse);
        origin.set(x,0,z).rotateY(-yaw);
        width=halfWidth;
        slope=tilt;
        java.util.Arrays.fill(patch,skull);
        for (int i=0;i+3<size;i+=4) {
            for (int j=0;j<4;j++) palm.transformDirection(a[j].set(points.get(i+j)).sub(crown)).sub(origin);
            sample(a[0],a[1],a[2]);
            sample(a[0],a[2],a[3]);
        }
        float sum=0,weights=0;
        for (int i=0;i<patch.length;i++) {
            float weight=1-(i/COLS+.5f)/ROWS;
            sum+=weight*Math.min(.16f,patch[i]-skull);
            weights+=weight;
        }
        // Critically damp the compressible layer only. The skull follows the
        // animated head without a delayed collision when the character nods.
        float target=.72f*sum/weights;
        float decay=(float)Math.exp(-28*dt);
        float error=offset-target, impulse=velocity+28*error;
        offset=target+(error+impulse*dt)*decay;
        velocity=(velocity-28*impulse*dt)*decay;
        pressing=true;
        plane=skull+offset;
        return plane;
    }

    private void sample(Vector3f p,Vector3f q,Vector3f r) {
        if (Math.max(p.z,Math.max(q.z,r.z))<0 || Math.min(p.z,Math.min(q.z,r.z))>.24f
                || Math.max(p.x,Math.max(q.x,r.x))<-width || Math.min(p.x,Math.min(q.x,r.x))>width) return;
        float ux=q.x-p.x, uz=q.z-p.z, vx=r.x-p.x, vz=r.z-p.z;
        float det=ux*vz-uz*vx;
        if (Math.abs(det)<1e-7f) return;
        for (int row=0;row<ROWS;row++) {
            float z=.24f*(row+.5f)/ROWS;
            for (int col=0;col<COLS;col++) {
                float x=width*((2*col+1f)/COLS-1);
                float u=((x-p.x)*vz-(z-p.z)*vx)/det;
                float v=((z-p.z)*ux-(x-p.x)*uz)/det;
                if (u<0 || v<0 || u+v>1) continue;
                float y=p.y+u*(q.y-p.y)+v*(r.y-p.y);
                int index=row*COLS+col;
                if (y<=.28f) patch[index]=Math.max(patch[index],y+slope*z);
            }
        }
    }

    void release() { pressing=false; offset=velocity=0; }

    // Render against the previous contact plane, but always measure the
    // uncompressed geometry so the pressure never feeds back into the solver.
    float depression(Vector3f vertex,Vector3f crown) {
        if (!pressing) return 0;
        palm.transformDirection(point.set(vertex).sub(crown)).sub(origin);
        float dx=Math.max(0,Math.abs(point.x)-width);
        float dz=Math.max(0,Math.max(-point.z,point.z-.35f));
        float t=Math.max(0,1-(dx*dx+dz*dz)/.036f);
        return Math.clamp(point.y+slope*point.z-plane,0f,.135f)*t*t*(3-2*t);
    }
}
