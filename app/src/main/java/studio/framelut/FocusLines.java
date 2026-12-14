package studio.framelut;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import static android.opengl.GLES30.*;

/** One pass after the LUT, in the exact GL viewport occupied by the image. */
final class FocusLines {
    private static final String VERTEX=
        "#version 300 es\n"+
        "layout(location=0) in vec3 point; uniform vec2 extent; out vec3 tint;\n"+
        "void main(){\n"+
        "  gl_Position=vec4(point.xy/extent*vec2(2.,-2.)+vec2(-1.,1.),0.,1.);\n"+
        "  tint=point.z<0.?vec3(.04):point.z<.5?vec3(1.):point.z<1.5?vec3(.17,1.,.34):vec3(.13,.84,1.);\n"+
        "}";
    private static final String FRAGMENT=
        "#version 300 es\nprecision highp float; in vec3 tint; out vec4 color;\n"+
        "void main(){color=vec4(tint,1.);}";
    private final FloatBuffer points=ByteBuffer.allocateDirect(SonyFocus.LIMIT*2*4*6*3*4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final int[] buffer=new int[1];
    private final int program,extent;

    FocusLines(){
        program=MonitorView.program(VERTEX,FRAGMENT);
        extent=glGetUniformLocation(program,"extent");
        glGenBuffers(1,buffer,0);
        glBindBuffer(GL_ARRAY_BUFFER,buffer[0]);
        glBufferData(GL_ARRAY_BUFFER,points.capacity()*4,null,GL_STREAM_DRAW);
        glBindBuffer(GL_ARRAY_BUFFER,0);
    }
    void draw(SonyFocus focus,int width,int height){
        points.clear();
        int stroke=Math.max(1,Math.round(Math.min(width,height)/480f));
        // Outline first. Green is reserved for the camera's focused state.
        for(int pass=0;pass<2;pass++)for(int i=0;i<focus.count;i++){
            SonyFocus.Box box=focus.boxes[i];
            int edge=pass==0?1:0,t=stroke+2*edge;
            int l=Math.round(width*box.left)-edge,r=Math.round(width*box.right)+edge;
            int top=Math.round(height*box.top)-edge,b=Math.round(height*box.bottom)+edge;
            if(r-l<=2*t||b-top<=2*t)continue;
            int tint=pass==0?-1:box.state==2?1:box.group==3?2:0;
            rect(l,top,r,top+t,tint);rect(l,b-t,r,b,tint);
            rect(l,top+t,l+t,b-t,tint);rect(r-t,top+t,r,b-t,tint);
        }
        if(points.position()==0)return;
        points.flip();
        glUseProgram(program);
        glUniform2f(extent,width,height);
        glBindBuffer(GL_ARRAY_BUFFER,buffer[0]);
        glBufferSubData(GL_ARRAY_BUFFER,0,points.remaining()*4,points);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0,3,GL_FLOAT,false,0,0);
        glDrawArrays(GL_TRIANGLES,0,points.remaining()/3);
        glDisableVertexAttribArray(0);
        glBindBuffer(GL_ARRAY_BUFFER,0);
    }
    private void rect(float l,float t,float r,float b,float c){
        points.put(l).put(t).put(c).put(r).put(t).put(c).put(r).put(b).put(c);
        points.put(l).put(t).put(c).put(r).put(b).put(c).put(l).put(b).put(c);
    }
}
