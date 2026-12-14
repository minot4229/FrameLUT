package studio.framelut;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;

import static android.opengl.EGL14.*;
import static android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
import static android.opengl.GLES30.*;

/** One external producer surface, rendered on a dedicated EGL thread. */
final class MonitorView extends TextureView implements TextureView.SurfaceTextureListener {
    interface Listener {
        /** Borrowed until lost(). Stop the producer on loss; the view owns the Surface. */
        void ready(Surface surface);
        void lost();
        void error(String message);
        void fps(int frames);
    }

    private final Listener listener;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final HandlerThread thread=new HandlerThread("FrameLUT-EGL");
    private final Handler gl;
    private volatile Renderer renderer;
    private volatile boolean released,visible=true;
    private volatile int[] size={1280,720};
    private volatile Look look=Look.ORIGINAL;
    private volatile int strength=100;

    MonitorView(Context c,Listener callback){
        super(c);
        listener=callback;
        thread.start();
        gl=new Handler(thread.getLooper());
        setSurfaceTextureListener(this);
    }

    void format(int width,int height){
        if(width<=0||height<=0||released)return;
        size=new int[]{width,height};
        redraw();
    }
    void grade(Look next,int amount){
        look=next==null?Look.ORIGINAL:next;
        strength=Math.max(0,Math.min(100,amount));
        redraw();
    }
    @Override public void setAlpha(float value){
        visible=value>0;
        super.setAlpha(value);
        if(visible)redraw();
    }
    private void redraw(){
        Renderer r=renderer;
        if(r!=null&&!released)gl.post(r::schedule);
    }
    void release(){
        if(Looper.myLooper()!=Looper.getMainLooper()){main.post(this::release);return;}
        if(released)return;
        released=true;
        if(renderer!=null)renderer.stop();
        thread.quitSafely();
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture output,int w,int h){
        if(released)return;
        Renderer r=new Renderer(output,w,h);
        renderer=r;
        gl.post(r::start);
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture output,int w,int h){
        Renderer r=renderer;
        if(r!=null&&r.output==output){
            r.width=w;r.height=h;
            redraw();
        }
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture output){}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture output){
        Renderer r=renderer;
        if(r==null||r.output!=output)return true;
        renderer=null;
        // Don't abandon the native window while the EGL thread is still swapping.
        if(r.cleaned)return true;
        r.ownsOutput=true;
        r.stop();
        return false;
    }

    private final class Renderer {
        final SurfaceTexture output;
        volatile int width,height;
        volatile boolean stopped;
        boolean announced,ownsOutput,cleaned; // UI thread
        // Everything below is confined to the EGL thread.
        EGLDisplay display=EGL_NO_DISPLAY;
        EGLContext context=EGL_NO_CONTEXT;
        EGLSurface window=EGL_NO_SURFACE;
        SurfaceTexture input;
        Surface producer,screen;
        final int[] textures=new int[3];
        final float[] matrix=new float[16];
        int program,transform,amount,frames;
        long interval;
        Look uploaded;
        int[] appliedSize;
        boolean pending,scheduled,hasFrame,failed;
        final Runnable report=this::reportFps;

        Renderer(SurfaceTexture output,int w,int h){
            this.output=output;width=w;height=h;
        }
        boolean active(){return !stopped&&!released&&renderer==this;}
        void start(){
            if(!active())return;
            try{
                initEgl();
                program=program();
                glUseProgram(program);
                transform=glGetUniformLocation(program,"transform");
                amount=glGetUniformLocation(program,"amount");
                glUniform1i(glGetUniformLocation(program,"source"),0);
                glUniform1i(glGetUniformLocation(program,"cube"),1);
                glUniform1i(glGetUniformLocation(program,"coordinates"),2);
                glDisable(GL_DITHER);
                glClearColor(0,0,0,1);
                glGenTextures(3,textures,0);
                bind(1,GL_TEXTURE_3D,GL_LINEAR);
                glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_R,GL_CLAMP_TO_EDGE);
                glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA8,1,1,1,0,GL_RGBA,GL_UNSIGNED_BYTE,null);
                bind(2,GL_TEXTURE_2D,GL_NEAREST);
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,1,1,0,GL_RGBA,GL_FLOAT,null);
                bind(0,GL_TEXTURE_EXTERNAL_OES,GL_LINEAR);
                checkGl();
                input=new SurfaceTexture(textures[0]);
                resizeInput();
                producer=new Surface(input);
                input.setOnFrameAvailableListener(frame->{
                    if(!active()||failed)return;
                    pending=true;
                    schedule();
                },gl);
                interval=SystemClock.uptimeMillis();
                gl.postDelayed(report,1000);
                main.post(()->{
                    if(!active())return;
                    announced=true;
                    listener.ready(producer);
                });
                schedule();
            }catch(RuntimeException|OutOfMemoryError e){fail(e);}
        }
        void initEgl(){
            display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
            int[] version=new int[2];
            require(display!=EGL_NO_DISPLAY&&eglInitialize(display,version,0,version,1));
            int[] attrs={EGL_RENDERABLE_TYPE,0x40, // EGL_OPENGL_ES3_BIT
                    EGL_SURFACE_TYPE,EGL_WINDOW_BIT,EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,
                    EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE};
            EGLConfig[] configs=new EGLConfig[1];
            int[] count=new int[1];
            require(eglChooseConfig(display,attrs,0,configs,0,1,count,0)&&count[0]>0);
            context=eglCreateContext(display,configs[0],EGL_NO_CONTEXT,
                    new int[]{EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE},0);
            require(context!=EGL_NO_CONTEXT);
            screen=new Surface(output);
            window=eglCreateWindowSurface(display,configs[0],screen,new int[]{EGL_NONE},0);
            require(window!=EGL_NO_SURFACE&&eglMakeCurrent(display,window,window,context));
        }
        void bind(int unit,int target,int filter){
            glActiveTexture(GL_TEXTURE0+unit);
            glBindTexture(target,textures[unit]);
            glTexParameteri(target,GL_TEXTURE_MIN_FILTER,filter);
            glTexParameteri(target,GL_TEXTURE_MAG_FILTER,filter);
            glTexParameteri(target,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
            glTexParameteri(target,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
        }
        void resizeInput(){
            int[] next=size;
            if(next==appliedSize)return;
            input.setDefaultBufferSize(next[0],next[1]);
            appliedSize=next;
        }
        void schedule(){
            if(!active()||failed||scheduled)return;
            scheduled=true;
            gl.post(this::draw);
        }
        void draw(){
            scheduled=false;
            if(!active()||failed)return;
            try{
                resizeInput();
                if(pending){
                    pending=false;
                    glActiveTexture(GL_TEXTURE0);
                    input.updateTexImage();
                    input.getTransformMatrix(matrix);
                    hasFrame=true;
                    frames++;
                }
                // Keep draining the producer behind the photo viewer. Only presentation
                // is suspended, avoiding a blocked swap into an invisible TextureView.
                if(!visible||!active())return;
                glClear(GL_COLOR_BUFFER_BIT);
                if(hasFrame){
                    int w=width,h=height;
                    float fit=Math.min((float)w/appliedSize[0],(float)h/appliedSize[1]);
                    int dw=Math.round(appliedSize[0]*fit),dh=Math.round(appliedSize[1]*fit);
                    glViewport((w-dw)/2,(h-dh)/2,dw,dh);
                    Look next=look;
                    int a=next.cubeSize()==0?0:strength;
                    if(a>0&&uploaded!=next)upload(next);
                    glUniformMatrix4fv(transform,1,false,matrix,0);
                    glUniform1f(amount,((a*255+50)/100)/255f);
                    glDrawArrays(GL_TRIANGLES,0,3);
                    checkGl();
                }
                require(eglSwapBuffers(display,window));
            }catch(RuntimeException|OutOfMemoryError e){fail(e);}
        }
        void upload(Look next){
            int n=next.cubeSize();
            glActiveTexture(GL_TEXTURE1);
            glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA8,n,n,n,0,GL_RGBA,GL_UNSIGNED_BYTE,next.cubeRgba());
            glActiveTexture(GL_TEXTURE2);
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,256,1,0,GL_RGBA,GL_FLOAT,next.cubeCoordinates());
            glActiveTexture(GL_TEXTURE0);
            checkGl();
            uploaded=next;
        }
        void reportFps(){
            if(!active()||failed)return;
            long now=SystemClock.uptimeMillis();
            int fps=Math.round(frames*1000f/Math.max(1,now-interval));
            frames=0;interval=now;
            main.post(()->{if(active()&&announced)listener.fps(fps);});
            gl.postDelayed(report,1000);
        }
        void fail(Throwable e){
            failed=true;
            if(!active())return;
            Log.e("FrameLUT","Monitor renderer",e);
            String message=program==0?"无法启动实时监看，请检查 OpenGL ES 3 和外部纹理支持"
                    :"实时预览渲染中断，请重新连接";
            main.post(()->{
                if(!active())return;
                listener.error(message);
                stop();
            });
        }
        void stop(){
            if(stopped)return;
            stopped=true;
            gl.post(this::dispose);
            if(announced){announced=false;listener.lost();}
        }
        void dispose(){
            gl.removeCallbacks(report);
            if(input!=null)input.setOnFrameAvailableListener(null);
            if(producer!=null)producer.release();
            if(input!=null)input.release();
            if(display!=EGL_NO_DISPLAY){
                eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
                if(window!=EGL_NO_SURFACE)eglDestroySurface(display,window);
                // All textures and programs are private to this context.
                if(context!=EGL_NO_CONTEXT)eglDestroyContext(display,context);
                eglReleaseThread();
                eglTerminate(display);
            }
            if(screen!=null)screen.release();
            main.post(()->{
                cleaned=true;
                if(ownsOutput)output.release();
            });
        }
    }

    private static void require(boolean ok){
        if(!ok)throw new IllegalStateException("EGL 0x"+Integer.toHexString(eglGetError()));
    }
    private static void checkGl(){
        int e=glGetError();
        if(e!=GL_NO_ERROR)throw new IllegalStateException("GLES 0x"+Integer.toHexString(e));
    }
    private static int shader(int type,String source){
        int shader=glCreateShader(type);
        glShaderSource(shader,source);
        glCompileShader(shader);
        int[] ok=new int[1];
        glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0)throw new IllegalStateException(glGetShaderInfoLog(shader));
        return shader;
    }
    private static int program(){
        int vs=shader(GL_VERTEX_SHADER,VERTEX),fs=shader(GL_FRAGMENT_SHADER,FRAGMENT);
        int result=glCreateProgram();
        glAttachShader(result,vs);
        glAttachShader(result,fs);
        glLinkProgram(result);
        glDeleteShader(vs);
        glDeleteShader(fs);
        int[] ok=new int[1];
        glGetProgramiv(result,GL_LINK_STATUS,ok,0);
        if(ok[0]==0)throw new IllegalStateException(glGetProgramInfoLog(result));
        return result;
    }
    private static final String VERTEX=
            "#version 300 es\n"+
            "uniform mat4 transform; out highp vec2 uv;\n"+
            "void main(){\n"+
            "  vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));\n"+
            "  gl_Position=vec4(p*2.0-1.0,0.0,1.0);\n"+
            "  uv=(transform*vec4(p,0.0,1.0)).xy;\n"+
            "}\n";
    private static final String FRAGMENT=
            "#version 300 es\n"+
            "#extension GL_OES_EGL_image_external_essl3 : require\n"+
            "precision highp float; in highp vec2 uv; out vec4 color;\n"+
            "uniform highp samplerExternalOES source; uniform highp sampler3D cube;\n"+
            "uniform highp sampler2D coordinates; uniform float amount;\n"+
            "void main(){\n"+
            "  vec3 rgb=texture(source,uv).rgb;\n"+
            "  if(amount>0.0){\n"+
            "    ivec3 i=ivec3(clamp(rgb,0.0,1.0)*255.0+0.5);\n"+
            "    vec3 xyz=vec3(texelFetch(coordinates,ivec2(i.r,0),0).r,\n"+
            "                  texelFetch(coordinates,ivec2(i.g,0),0).g,\n"+
            "                  texelFetch(coordinates,ivec2(i.b,0),0).b);\n"+
            "    rgb=mix(rgb,texture(cube,xyz).rgb,amount);\n"+
            "  }\n"+
            "  color=vec4(rgb,1.0);\n"+
            "}\n";
}
