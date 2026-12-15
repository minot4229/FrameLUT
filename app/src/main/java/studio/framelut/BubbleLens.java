package studio.framelut;

/** A bounded lens over hex coordinates. Positions and diameters are in screen pixels. */
final class BubbleLens {
    private final float hw,hh,rx,ry,limit;
    final float step;
    float x,y,diameter;

    BubbleLens(int width,int height,float density,float zoom){
        hw=width*.5f;hh=height*.5f;
        rx=Math.min(hw,hh*1.2f)*.98f;
        ry=Math.min(hh,hw*1.2f)*.98f;
        step=.54f*Math.min(rx,ry)*zoom;
        limit=Math.max(density*4f,step*.042f);
    }
    boolean project(float dx,float dy){
        float u=dx*step/rx,v=dy*step/ry;
        float t2=u*u+v*v;
        if(t2>5)return false;
        // r / (1+r³)^(1/3) approaches the edge smoothly. Its derivative k⁴
        // shrinks the outer rows into dots without truncating the circles.
        float k=(float)(1/Math.cbrt(1+t2*Math.sqrt(t2)));
        x=hw+dx*step*k;y=hh+dy*step*k;
        float room=Math.min(hw-Math.abs(x-hw),hh-Math.abs(y-hh));
        diameter=Math.min(step*k*k*k*k,2*room);
        return diameter>=limit;
    }
}
