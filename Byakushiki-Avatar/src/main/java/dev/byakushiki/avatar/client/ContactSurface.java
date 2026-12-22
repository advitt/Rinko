package dev.byakushiki.avatar.client;

import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Arrays;

/** Per-frame surface in camera-relative world coordinates. No readback from the GPU. */
public final class ContactSurface {
    private final Vector3f[] corner={new Vector3f(),new Vector3f(),new Vector3f(),new Vector3f()};
    private float[] triangles=new float[9*512];
    private int size;

    void clear(){ size=0; }

    public void vertex(Matrix4f matrix,int index,float x,float y,float z) {
        matrix.transformPosition(x,y,z,corner[index]);
        if(index==3) {
            triangle(corner[0],corner[1],corner[2]);
            triangle(corner[0],corner[2],corner[3]);
        }
    }

    private static final int[][] SIDES={{0,1,3,2},{4,5,7,6},{0,2,6,4},{1,3,7,5},{0,1,5,4},{2,3,7,6}};
    void skin(net.minecraft.client.util.math.MatrixStack.Entry entry,String path,int index,
              net.minecraft.client.model.ModelPart.Cuboid box) {
        for(var face:SIDES) for(int j=0;j<4;j++) {
            int v=face[j];
            vertex(entry.getPositionMatrix(),j,((v&1)==0?box.minX:box.maxX)/16,
                    ((v&2)==0?box.minY:box.maxY)/16,((v&4)==0?box.minZ:box.maxZ)/16);
        }
    }

    private void triangle(Vector3f a,Vector3f b,Vector3f c) {
        if(size>=9*16384) return;
        if(size==triangles.length) triangles=Arrays.copyOf(triangles,size*2);
        triangles[size++]=a.x; triangles[size++]=a.y; triangles[size++]=a.z;
        triangles[size++]=b.x-a.x; triangles[size++]=b.y-a.y; triangles[size++]=b.z-a.z;
        triangles[size++]=c.x-a.x; triangles[size++]=c.y-a.y; triangles[size++]=c.z-a.z;
    }

    // Cast the centre and the four edges of the wrist along the actual sleeve.
    double reach(Vec3d source,Vec3d target,double radius) {
        var dir=target.subtract(source);
        if(size==0 || dir.lengthSquared()<1e-6) return 1;
        var across=dir.crossProduct(Math.abs(dir.normalize().y)>.95?new Vec3d(1,0,0):new Vec3d(0,1,0)).normalize().multiply(radius);
        var up=dir.crossProduct(across).normalize().multiply(radius);
        return reach(source,dir,across,up);
    }

    // The skin cuff is rectangular. Use its rendered axes, including roll and slim arms.
    double reach(Vec3d origin,Vec3d direction,org.joml.Quaternionf sleeve,float scale,boolean slim) {
        if(size==0) return 1;
        var x=sleeve.transform(new Vector3f((slim?1.64f:2.14f)*scale/16,0,0));
        var z=sleeve.transform(new Vector3f(0,0,2.14f*scale/16));
        return reach(origin,direction,new Vec3d(x.x,x.y,x.z),new Vec3d(z.x,z.y,z.z));
    }

    private double reach(Vec3d source,Vec3d dir,Vec3d across,Vec3d up) {
        double t=ray(source,dir,1);
        t=ray(source.add(across),dir,t);
        t=ray(source.subtract(across),dir,t);
        t=ray(source.add(up),dir,t);
        t=ray(source.subtract(up),dir,t);
        t=ray(source.add(across).add(up),dir,t);
        t=ray(source.add(across).subtract(up),dir,t);
        t=ray(source.subtract(across).add(up),dir,t);
        return ray(source.subtract(across).subtract(up),dir,t);
    }

    private double ray(Vec3d o,Vec3d d,double closest) {
        var f=triangles;
        for(int i=0;i<size;i+=9) {
            double ux=f[i+3],uy=f[i+4],uz=f[i+5];
            double vx=f[i+6],vy=f[i+7],vz=f[i+8];
            double px=d.y*vz-d.z*vy,py=d.z*vx-d.x*vz,pz=d.x*vy-d.y*vx;
            double det=ux*px+uy*py+uz*pz;
            if(Math.abs(det)<1e-9) continue;
            double x=o.x-f[i],y=o.y-f[i+1],z=o.z-f[i+2];
            double u=(x*px+y*py+z*pz)/det;
            if(u<0 || u>1) continue;
            double qx=y*uz-z*uy,qy=z*ux-x*uz,qz=x*uy-y*ux;
            double v=(d.x*qx+d.y*qy+d.z*qz)/det;
            if(v<0 || u+v>1) continue;
            double t=(vx*qx+vy*qy+vz*qz)/det;
            if(t>0 && t<closest) closest=t;
        }
        return closest;
    }
}
