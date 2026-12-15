package studio.framelut;

import android.graphics.Bitmap;
import android.opengl.*;
import java.nio.*;
import static android.opengl.EGL14.*;
import static android.opengl.GLES30.*;

/** Offscreen Android check of both production shaders and AF placement. */
public class RemoteGlTest {
    static void check(boolean ok){if(!ok)throw new AssertionError("EGL "+eglGetError()+" GL "+glGetError());}
    static int pixel(int x,int y){
        ByteBuffer b=ByteBuffer.allocateDirect(4);
        glReadPixels(x,119-y,1,1,GL_RGBA,GL_UNSIGNED_BYTE,b);
        return (b.get(0)&255)<<16|(b.get(1)&255)<<8|(b.get(2)&255);
    }
    static void checkAids(int program){
        int assist=glGetUniformLocation(program,"assist");
        int aspect=glGetUniformLocation(program,"aspect");
        int amount=glGetUniformLocation(program,"amount");
        glUniform1f(glGetUniformLocation(program,"detail"),0);
        glUniform1f(glGetUniformLocation(program,"threshold"),.20f);
        glUniform1i(assist,MonitorView.ZEBRA);
        glDrawArrays(GL_TRIANGLES,0,3);
        check(pixel(80,10)!=pixel(85,10)&&pixel(80,100)==0x222222);

        glUniform1i(assist,MonitorView.PEAKING);
        glUniform1i(glGetUniformLocation(program,"peakColor"),2);
        glUniform1f(glGetUniformLocation(program,"sensitivity"),.025f);
        glDrawArrays(GL_TRIANGLES,0,3);
        int edge=pixel(80,59);
        check((edge>>16)<32&&((edge>>8)&255)>230&&(edge&255)>240&&pixel(80,10)==0xff0000);
        glUniform1i(assist,0);glUniform1f(aspect,1);
        glDrawArrays(GL_TRIANGLES,0,3);
        check(pixel(10,100)<0x222222&&pixel(80,100)==0x222222);
        glUniform1f(aspect,0);

        MonitorView.Histogram graph=new MonitorView.Histogram();
        check(graph.due(100,false)&&!graph.due(110,false)&&graph.due(110,true));
        glUseProgram(program);graph.sample();
        glBindFramebuffer(GL_FRAMEBUFFER,graph.frames[1]);
        ByteBuffer bins=ByteBuffer.allocateDirect(64*32*4);
        glReadPixels(0,0,64,32,GL_RGBA,GL_UNSIGNED_BYTE,bins);
        int total=0;
        for(int i=0;i<64*32;i++)total+=bins.get(i*4)&255;
        check(total==96*64&&(bins.get((2*64+8)*4)&255)==192&&(bins.get((29*64+13)*4)&255)==192);
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        graph.draw(160,120,160,120,.25f);
        check(glGetError()==GL_NO_ERROR);
        glUseProgram(program);glViewport(0,0,160,120);

        // Force all graded pixels to white to distinguish analysis positions.
        glActiveTexture(GL_TEXTURE1);
        ByteBuffer white=ByteBuffer.allocateDirect(32);
        for(int i=0;i<32;i++)white.put(i,(byte)255);
        glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA8,2,2,2,0,GL_RGBA,GL_UNSIGNED_BYTE,white);
        glActiveTexture(GL_TEXTURE2);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,256,1,0,GL_RGBA,GL_UNSIGNED_BYTE,ByteBuffer.allocateDirect(1024));
        glActiveTexture(GL_TEXTURE0);
        glUniform1f(amount,1);
        glUniform1i(assist,MonitorView.FALSE_COLOR);
        glDrawArrays(GL_TRIANGLES,0,3);
        check((pixel(80,100)&255)>240);
        glUniform1i(assist,MonitorView.FALSE_COLOR|MonitorView.POST_LUT);
        glDrawArrays(GL_TRIANGLES,0,3);
        check((pixel(80,100)>>16)>240&&(pixel(80,100)&255)<32);
        glUniform1i(assist,0);glUniform1f(amount,0);
        glDrawArrays(GL_TRIANGLES,0,3);
        check(pixel(80,100)==0x222222);
    }
    static void render(){
        glDisable(GL_DITHER);
        int uvc=MonitorView.monitorProgram(false);
        glDeleteProgram(uvc);
        int program=MonitorView.monitorProgram(true);
        glUseProgram(program);
        int[] textures=new int[3];glGenTextures(3,textures,0);
        for(int i=0;i<3;i++){
            int target=i==1?GL_TEXTURE_3D:GL_TEXTURE_2D;
            glActiveTexture(GL_TEXTURE0+i);glBindTexture(target,textures[i]);
            glTexParameteri(target,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
            glTexParameteri(target,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
            glUniform1i(glGetUniformLocation(program,new String[]{"source","cube","coordinates"}[i]),i);
        }
        glActiveTexture(GL_TEXTURE0);
        Bitmap test=Bitmap.createBitmap(80,60,Bitmap.Config.ARGB_8888);
        test.eraseColor(0xff222222);
        GLUtils.texImage2D(GL_TEXTURE_2D,0,test,0);
        for(int y=0;y<30;y++)for(int x=0;x<80;x++)test.setPixel(x,y,0xffff0000);
        GLUtils.texSubImage2D(GL_TEXTURE_2D,0,0,0,test);test.recycle();
        float[] m=new float[16];Matrix.setIdentityM(m,0);m[5]=-1;m[13]=1;
        glUniformMatrix4fv(glGetUniformLocation(program,"transform"),1,false,m,0);
        glUniform2f(glGetUniformLocation(program,"texel"),1f/80,1f/60);
        glUniform1f(glGetUniformLocation(program,"detail"),1);
        glViewport(0,0,160,120);
        glDrawArrays(GL_TRIANGLES,0,3);
        check(pixel(80,10)==0xff0000&&pixel(80,100)==0x222222);
        glUniform2f(glGetUniformLocation(program,"extent"),160,120);
        int guides=glGetUniformLocation(program,"guides");
        glUniform1i(guides,1);glDrawArrays(GL_TRIANGLES,0,3);
        check(pixel(53,85)>0x222222&&pixel(75,80)>0x222222&&pixel(80,87)==0x222222);
        glUniform1i(guides,2);glDrawArrays(GL_TRIANGLES,0,3);
        check(pixel(80,87)>0x222222&&pixel(120,90)>0x222222&&pixel(53,85)==0x222222);
        glUniform1i(guides,3);glDrawArrays(GL_TRIANGLES,0,3);
        check(pixel(53,85)>0x222222&&pixel(120,90)>0x222222);
        glUniform1i(guides,0);glDrawArrays(GL_TRIANGLES,0,3);
        checkAids(program);
        ByteBuffer b=ByteBuffer.allocate(192).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(16).putInt(16).putInt(32).putInt(128);
        b.putShort(32,(short)0x68);
        b.position(88);b.putInt(160).putInt(120).putShort((short)1);
        b.position(104);b.putShort((short)1).putShort((short)2).putInt(0);
        b.putInt(70).putInt(40).putInt(20).putInt(60);
        FocusLines lines=new FocusLines();
        lines.draw(SonyFocus.parse(b.array(),16,6),160,120);
        int border=pixel(40,40);
        check((border&0x00ff00)==0xff00&&(border>>16)<70);
        check(pixel(70,40)==0xff0000&&pixel(38,40)==0xff0000&&glGetError()==GL_NO_ERROR);
        System.out.println("PASS: UVC/Sony shaders, orientation, grids, AF, zebra, peaking, aspect guide, GPU histogram, pre/post false colour and reset");
    }
    public static void main(String[] args){
        EGLDisplay d=eglGetDisplay(EGL_DEFAULT_DISPLAY);
        check(eglInitialize(d,new int[2],0,new int[2],0));
        int[] config={EGL_RENDERABLE_TYPE,0x40,EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,
            EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE};
        EGLConfig[] list=new EGLConfig[1];
        check(eglChooseConfig(d,config,0,list,0,1,new int[1],0)&&list[0]!=null);
        EGLContext c=eglCreateContext(d,list[0],EGL_NO_CONTEXT,new int[]{EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE},0);
        EGLSurface s=eglCreatePbufferSurface(d,list[0],new int[]{EGL_WIDTH,160,EGL_HEIGHT,120,EGL_NONE},0);
        check(eglMakeCurrent(d,s,s,c));
        try{render();}
        finally{
            eglMakeCurrent(d,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
            eglDestroySurface(d,s);eglDestroyContext(d,c);eglTerminate(d);
        }
    }
}
