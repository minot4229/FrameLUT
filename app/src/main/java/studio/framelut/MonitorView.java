package studio.framelut;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.SurfaceTexture;
import android.opengl.GLUtils;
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
import java.util.concurrent.atomic.AtomicReference;

import static android.opengl.EGL14.*;
import static android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
import static android.opengl.GLES30.*;

/** One external producer surface, rendered on a dedicated EGL thread. */
final class MonitorView extends TextureView implements TextureView.SurfaceTextureListener {
    static final int ZEBRA=1,PEAKING=2,FALSE_COLOR=4,POST_LUT=8,HISTOGRAM=16;
    private static final class Aids {
        final int mask,peakColor;
        final float threshold,sensitivity,aspect;
        Aids(int mask,int level,int color,int sensitivity,float aspect){
            this.mask=mask;threshold=level*.01f;peakColor=color;
            this.sensitivity=sensitivity==0?.21f:sensitivity==1?.12f:.055f;
            this.aspect=aspect;
        }
    }
    private volatile Aids aids=new Aids(0,95,0,1,0);
    private final float density;
    interface Listener {
        /** Borrowed until lost(). Null for Remote, where the renderer consumes JPEGs. */
        void ready(Surface surface);
        void remoteSize(int width,int height);
        void diagnostic(String stage);
        void lost();
        void error(String message);
        void fps(int frames);
    }

    private final Listener listener;
    private final boolean remote;
    private volatile boolean showFocus=true,enhance=true;
    private volatile int guides;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final HandlerThread thread=new HandlerThread("FrameLUT-EGL");
    private final Handler gl;
    private volatile Renderer renderer;
    private volatile long updates;
    long updates(){return updates;}
    private volatile boolean released,visible=true;
    private volatile int[] size={1280,720};
    private volatile Look look=Look.ORIGINAL;
    private volatile int strength=100;

    MonitorView(Context c,Listener callback,boolean remote){
        super(c);
        listener=callback;this.remote=remote;
        density=c.getResources().getDisplayMetrics().density;
        thread.start();
        gl=new Handler(thread.getLooper());
        setSurfaceTextureListener(this);
    }
    void options(boolean focus,boolean detail){
        showFocus=focus;enhance=detail;redraw();
    }
    void aids(int mask,int level,int color,int sensitivity,float aspect){
        aids=new Aids(mask,level,color,sensitivity,aspect);
        redraw();
    }
    void guides(int mask){
        if(guides==mask)return;
        guides=mask;redraw();
    }
    static final class RemoteFrame {
        final byte[] bytes;
        final int offset,length;
        final long arrived=System.nanoTime();
        RemoteFrame(byte[] data,int start,int count){bytes=data;offset=start;length=count;}
    }
    void frame(byte[] data,int offset,int length){
        Renderer r=renderer;
        if(!remote||!visible||r==null||!r.active())return;
        // Never queue more than one undecoded frame behind the EGL thread.
        if(r.latest.getAndSet(new RemoteFrame(data,offset,length))==null)gl.post(r::renderRemote);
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
        final AtomicReference<RemoteFrame> latest=new AtomicReference<>();
        // Everything below is confined to the EGL thread.
        EGLDisplay display=EGL_NO_DISPLAY;
        EGLContext context=EGL_NO_CONTEXT;
        EGLSurface window=EGL_NO_SURFACE;
        SurfaceTexture input;
        Surface producer,screen;
        final int[] textures=new int[3];
        final float[] matrix=new float[16];
        int program,transform,amount,frames;
        int detail,gridMask,extent,assist,threshold,peakColor,sensitivity,aspect,texel;
        Histogram histogram;
        final BitmapFactory.Options opts=new BitmapFactory.Options();
        Bitmap bitmap;
        SonyFocus focus=SonyFocus.NONE;
        FocusLines lines;
        long elapsed,latestAt;
        int samples,withBox,withLock,maxBoxes;
        boolean described,seenBox,seenLock;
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
                program=monitorProgram(remote);
                glUseProgram(program);
                transform=glGetUniformLocation(program,"transform");
                amount=glGetUniformLocation(program,"amount");
                detail=glGetUniformLocation(program,"detail");
                gridMask=glGetUniformLocation(program,"guides");
                extent=glGetUniformLocation(program,"extent");
                assist=glGetUniformLocation(program,"assist");
                threshold=glGetUniformLocation(program,"threshold");
                peakColor=glGetUniformLocation(program,"peakColor");
                sensitivity=glGetUniformLocation(program,"sensitivity");
                aspect=glGetUniformLocation(program,"aspect");
                texel=glGetUniformLocation(program,"texel");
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
                if(remote){
                    bind(0,GL_TEXTURE_2D,GL_LINEAR);
                    // Android bitmap rows start at the top of the image.
                    android.opengl.Matrix.setIdentityM(matrix,0);
                    matrix[5]=-1;matrix[13]=1;
                    lines=new FocusLines();
                }else{
                    bind(0,GL_TEXTURE_EXTERNAL_OES,GL_LINEAR);
                    input=new SurfaceTexture(textures[0]);
                    resizeInput();
                    producer=new Surface(input);
                    input.setOnFrameAvailableListener(frame->{
                        if(!active()||failed)return;
                        pending=true;
                        schedule();
                    },gl);
                }
                checkGl();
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
            if(remote)return;
            int[] next=size;
            if(next==appliedSize)return;
            input.setDefaultBufferSize(next[0],next[1]);
            appliedSize=next;
        }
        private final Runnable clearFocus=()->{
            if(active()&&focus.count!=0&&SystemClock.uptimeMillis()-latestAt>=360){
                focus=SonyFocus.NONE;schedule();
            }
        };
        void renderRemote(){
            RemoteFrame f=latest.getAndSet(null);
            if(f==null||!active()||failed||!visible)return;
            try{
                opts.inBitmap=null;opts.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(f.bytes,f.offset,f.length,opts);
                int w=opts.outWidth,h=opts.outHeight;
                if(w<=0||h<=0||w>4096||h>4096||(long)w*h>9000000)return;
                boolean resized=bitmap==null||bitmap.getWidth()!=w||bitmap.getHeight()!=h;
                if(resized&&bitmap!=null){bitmap.recycle();bitmap=null;}
                opts.inJustDecodeBounds=false;opts.inMutable=true;opts.inBitmap=bitmap;
                Bitmap decoded;
                try{decoded=BitmapFactory.decodeByteArray(f.bytes,f.offset,f.length,opts);}
                catch(IllegalArgumentException badJpeg){return;}
                if(decoded==null)return;
                bitmap=decoded;
                glActiveTexture(GL_TEXTURE0);
                if(resized){
                    appliedSize=new int[]{w,h};
                    GLUtils.texImage2D(GL_TEXTURE_2D,0,bitmap,0);
                    main.post(()->{if(active())listener.remoteSize(w,h);});
                }else GLUtils.texSubImage2D(GL_TEXTURE_2D,0,0,0,bitmap);
                focus=SonyFocus.parse(f.bytes,f.offset,f.length);
                if(!described){
                    described=true;
                    listener.diagnostic("取景元数据 v"+focus.version+" · "+focus.bytes+" 字节 · 图像起点 "+f.offset);
                }
                gl.removeCallbacks(clearFocus);
                if(focus.count>0){
                    latestAt=SystemClock.uptimeMillis();gl.postDelayed(clearFocus,380);
                    withBox++;maxBoxes=Math.max(maxBoxes,focus.count);
                    if(!seenBox){seenBox=true;listener.diagnostic("已收到机身对焦区域");}
                    if(focus.locked>0){
                        withLock++;
                        if(!seenLock){seenLock=true;listener.diagnostic("机身已报告合焦");}
                    }
                }
                hasFrame=true;frames++;updates++;
                draw();
                elapsed+=System.nanoTime()-f.arrived;
                if(++samples==120){
                    listener.diagnostic("取景处理 "+(elapsed/100000L/samples/10.0)+" ms/帧 · 120 帧中有框 "+withBox+
                        " · 合焦 "+withLock+" · 最多 "+maxBoxes+" 框");
                    elapsed=0;samples=withBox=withLock=maxBoxes=0;
                }
            }catch(RuntimeException|OutOfMemoryError e){fail(e);}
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
                    frames++;updates++;
                }
                // Keep draining the producer behind the photo viewer. Only presentation
                // is suspended, avoiding a blocked swap into an invisible TextureView.
                if(!visible||!active())return;
                glClear(GL_COLOR_BUFFER_BIT);
                if(hasFrame){
                    int w=width,h=height;
                    float fit=Math.min((float)w/appliedSize[0],(float)h/appliedSize[1]);
                    int dw=Math.round(appliedSize[0]*fit),dh=Math.round(appliedSize[1]*fit);
                    glUseProgram(program);
                    Look next=look;
                    int a=next.cubeSize()==0?0:strength;
                    if(a>0&&uploaded!=next)upload(next);
                    glUniformMatrix4fv(transform,1,false,matrix,0);
                    float mix=((a*255+50)/100)/255f;
                    float sharpen=remote&&enhance&&dw>appliedSize[0]?1f:0f;
                    glUniform2f(extent,dw,dh);
                    glUniform2f(texel,1f/appliedSize[0],1f/appliedSize[1]);
                    Aids options=aids;
                    boolean graph=(options.mask&HISTOGRAM)!=0;
                    if(graph){
                        if(histogram==null){
                            histogram=new Histogram();
                            glUseProgram(program);
                        }
                        boolean post=(options.mask&POST_LUT)!=0;
                        if(histogram.due(SystemClock.uptimeMillis(),post)){
                            // Downsample the input or grade, excluding all guide, AF
                            // and false-colour pixels from the exposure calculation.
                            glUniform1i(gridMask,0);glUniform1i(assist,0);
                            glUniform1f(aspect,0);
                            glUniform1f(detail,post?sharpen:0);
                            glUniform1f(amount,post?mix:0);
                            histogram.sample();
                            glUseProgram(program);
                        }
                    }
                    glViewport((w-dw)/2,(h-dh)/2,dw,dh);
                    glUniform1i(gridMask,guides);
                    glUniform1i(assist,options.mask);
                    glUniform1f(threshold,options.threshold);
                    glUniform1i(peakColor,options.peakColor);
                    glUniform1f(sensitivity,options.sensitivity);
                    glUniform1f(aspect,options.aspect);
                    glUniform1f(detail,sharpen);glUniform1f(amount,mix);
                    glDrawArrays(GL_TRIANGLES,0,3);
                    if(remote&&showFocus&&focus.count>0)lines.draw(focus,dw,dh);
                    if(graph)histogram.draw(w,h,dw,dh,density);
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
            gl.removeCallbacks(clearFocus);latest.set(null);
            if(bitmap!=null){bitmap.recycle();bitmap=null;opts.inBitmap=null;}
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
    static int monitorProgram(boolean remote){
        return program(VERTEX,remote?REMOTE_FRAGMENT:FRAGMENT);
    }
    static int program(String vertex,String fragment){
        int vs=shader(GL_VERTEX_SHADER,vertex),fs=shader(GL_FRAGMENT_SHADER,fragment);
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
    /**
     * A small, all-GPU luma scope. First render the preview shader into a 96 x 64
     * target. Scatter one point per sample into 64 bins using additive blending.
     * Each of the 32 rows sees at most 192 samples, so even pure black/white
     * frames count exactly in RGBA8 without float-blend extensions or readback.
     */
    static final class Histogram {
        private static final String SCATTER=
            "#version 300 es\nprecision highp float;uniform highp sampler2D samples;\n"+
            "void main(){\n"+
            "  int i=gl_VertexID;\n"+
            "  vec3 c=texelFetch(samples,ivec2(i%96,i/96),0).rgb;\n"+
            "  float b=min(63.,floor(dot(c,vec3(.2126,.7152,.0722))*64.));\n"+
            "  vec2 p=(vec2(b,float(i/192))+.5)/vec2(64.,32.);\n"+
            "  gl_Position=vec4(p*2.-1.,0.,1.);gl_PointSize=1.;\n"+
            "}";
        private static final String INCREMENT=
            "#version 300 es\nprecision highp float;out vec4 color;\n"+
            "void main(){color=vec4(1./255.,0.,0.,0.);}";
        private static final String BARS=
            "#version 300 es\nprecision highp float;uniform highp sampler2D counts;\n"+
            "out vec2 pos;flat out float level;\n"+
            "void main(){\n"+
            "  int b=gl_VertexID/6, k=gl_VertexID%6;\n"+
            "  vec2 v=vec2(k==1||k==2||k==4?1.:0.,k==2||k==4||k==5?1.:0.);\n"+
            "  pos=vec2((float(b)+v.x)/64.,v.y);\n"+
            "  float n=0.;\n"+
            "  for(int i=0;i<32;i++)n+=texelFetch(counts,ivec2(b,i),0).r;\n"+
            "  level=log2(1.+n*255.)/log2(6145.);\n"+
            "  gl_Position=vec4(pos*2.-1.,0.,1.);\n"+
            "}";
        private static final String PLOT=
            "#version 300 es\nprecision highp float;in vec2 pos;flat in float level;out vec4 color;\n"+
            "void main(){\n"+
            "  vec2 d=abs(fract(pos*vec2(4.,2.)+.5)-.5);\n"+
            "  float grid=min(d.x,d.y)<.012?.13:0.;\n"+
            "  bool edge=pos.x<.015625||pos.x>.984375;\n"+
            "  vec3 ink=edge?vec3(1.,.54,.35):vec3(.91,.94,.95);\n"+
            "  color=pos.y<=level?vec4(ink,.94):vec4(vec3(.044,.052,.062)+grid,.78);\n"+
            "}";
        final int scatter,plot;
        final int[] frames=new int[2],textures=new int[2];
        private long next;
        private boolean after;
        Histogram(){
            scatter=program(SCATTER,INCREMENT);
            plot=program(BARS,PLOT);
            glUseProgram(scatter);glUniform1i(glGetUniformLocation(scatter,"samples"),3);
            glUseProgram(plot);glUniform1i(glGetUniformLocation(plot,"counts"),3);
            glGenTextures(2,textures,0);glGenFramebuffers(2,frames,0);
            glActiveTexture(GL_TEXTURE3);
            for(int i=0;i<2;i++){
                glBindTexture(GL_TEXTURE_2D,textures[i]);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,i==0?96:64,i==0?64:32,0,GL_RGBA,GL_UNSIGNED_BYTE,null);
                glBindFramebuffer(GL_FRAMEBUFFER,frames[i]);
                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,textures[i],0);
                if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)
                    throw new IllegalStateException("Incomplete histogram target");
            }
            glActiveTexture(GL_TEXTURE0);
            glBindFramebuffer(GL_FRAMEBUFFER,0);
        }
        boolean due(long now,boolean post){
            if(now<next&&after==post)return false;
            after=post;next=now+120;
            return true;
        }
        void sample(){
            glBindFramebuffer(GL_FRAMEBUFFER,frames[0]);glViewport(0,0,96,64);
            glDrawArrays(GL_TRIANGLES,0,3);
            glBindFramebuffer(GL_FRAMEBUFFER,frames[1]);glViewport(0,0,64,32);
            glClear(GL_COLOR_BUFFER_BIT);
            glActiveTexture(GL_TEXTURE3);glBindTexture(GL_TEXTURE_2D,textures[0]);
            glUseProgram(scatter);
            glEnable(GL_BLEND);glBlendFunc(GL_ONE,GL_ONE);
            glDrawArrays(GL_POINTS,0,96*64);
            glDisable(GL_BLEND);glActiveTexture(GL_TEXTURE0);
            glBindFramebuffer(GL_FRAMEBUFFER,0);
        }
        void draw(int w,int h,int dw,int dh,float density){
            int gap=Math.round(8*density);
            // Landscape has a connection badge on the left and tools at the
            // top centre. Portrait keeps the tools on the right instead.
            boolean wide=w>h;
            int right=Math.min((w+dw)/2-gap,w-Math.round(80*density));
            int width=Math.min(Math.round(128*density),dw/3);
            if(wide)width=Math.min(width,right-w/2-Math.round(70*density));
            int height=Math.min(Math.round(width*.44f),dh/4);
            if(width<1||height<1)return;
            int left=wide?right-width:(w-dw)/2+gap;
            int top=(h-dh)/2+gap;
            if(!wide)top=Math.max(top,Math.round(120*density));
            glViewport(left,h-top-height,width,height);
            glUseProgram(plot);
            glActiveTexture(GL_TEXTURE3);glBindTexture(GL_TEXTURE_2D,textures[1]);
            glEnable(GL_BLEND);glBlendFuncSeparate(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ZERO,GL_ONE);
            glDrawArrays(GL_TRIANGLES,0,64*6);
            glDisable(GL_BLEND);glActiveTexture(GL_TEXTURE0);
        }
    }

    private static final String VERTEX=
            "#version 300 es\n"+
            "uniform mat4 transform; out highp vec2 uv; out highp vec2 frame;\n"+
            "void main(){\n"+
            "  vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));\n"+
            "  gl_Position=vec4(p*2.0-1.0,0.0,1.0);\n"+
            "  frame=p;uv=(transform*vec4(p,0.0,1.0)).xy;\n"+
            "}\n";
    private static final String COMMON=
            "precision highp float; in highp vec2 uv; in highp vec2 frame; out vec4 color;\n"+
            "uniform highp sampler3D cube; uniform highp sampler2D coordinates; uniform float amount;\n"+
            "uniform int guides,assist,peakColor;uniform vec2 extent,texel;\n"+
            "uniform float detail,threshold,sensitivity,aspect;\n"+
            "const vec3 LUMA=vec3(.2126,.7152,.0722);\n";
    private static final String GRADE=
            "void main(){\n"+
            "  vec3 rgb=texture(source,uv).rgb;\n"+
            "  float before=dot(rgb,LUMA),peak=0.;\n"+
            // Use the ungraded neighbours for both focus tools. No extra taps
            // when peaking and the existing enlarged-remote detail pass are off.
            "  if(detail>0.||(assist&2)!=0){\n"+
            "    vec2 x=vec2(texel.x,0.),y=vec2(0.,texel.y);\n"+
            "    float l=dot(texture(source,uv-x).rgb,LUMA),r=dot(texture(source,uv+x).rgb,LUMA);\n"+
            "    float t=dot(texture(source,uv-y).rgb,LUMA),b=dot(texture(source,uv+y).rgb,LUMA);\n"+
            "    float edge=before-.25*(l+r+t+b);\n"+
            "    peak=max(max(abs(l-r),abs(t-b)),abs(edge));\n"+
            "    float boost=.42*smoothstep(.008,.04,abs(edge))*clamp(edge,-.08,.08);\n"+
            "    rgb=clamp(rgb+detail*boost,0.,1.);\n"+
            "  }\n"+
            "  if(amount>0.0){\n"+
            "    ivec3 i=ivec3(clamp(rgb,0.0,1.0)*255.0+0.5);\n"+
            "    vec3 xyz=vec3(texelFetch(coordinates,ivec2(i.r,0),0).r,\n"+
            "                  texelFetch(coordinates,ivec2(i.g,0),0).g,\n"+
            "                  texelFetch(coordinates,ivec2(i.b,0),0).b);\n"+
            "    rgb=mix(rgb,texture(cube,xyz).rgb,amount);\n"+
            "  }\n"+
            "  if((assist&7)!=0){\n"+
            "    float y=(assist&8)!=0?dot(rgb,LUMA):before;\n"+
            "    if((assist&4)!=0){\n"+
            "      rgb=y<.05?vec3(.47,.13,.78):y<.15?vec3(.08,.32,1.):\n"+
            "          y>=.95?vec3(1.,.12,.08):y>=.9?vec3(1.,.89,.13):\n"+
            "          y>=.4&&y<.5?vec3(.22,.84,.45):y>=.6&&y<.7?vec3(1.,.56,.74):vec3(y);\n"+
            "    }\n"+
            "    if((assist&1)!=0&&y>=threshold-.00001){\n"+
            "      float pitch=clamp(min(extent.x,extent.y)/65.,10.,32.);\n"+
            "      float stripe=step(.5,fract((gl_FragCoord.x+gl_FragCoord.y)/pitch));\n"+
            "      rgb=mix(rgb,vec3(stripe),.82);\n"+
            "    }\n"+
            "    if((assist&2)!=0){\n"+
            "      vec3 ink=peakColor==1?vec3(1.,.93,.12):peakColor==2?vec3(.02,.95,1.):vec3(1.,.06,.12);\n"+
            "      rgb=mix(rgb,ink,smoothstep(sensitivity,sensitivity*1.5,peak));\n"+
            "    }\n"+
            "  }\n"+
            "  if(aspect>0.){\n"+
            "    vec2 crop=.5*min(extent,vec2(extent.y*aspect,extent.x/aspect));\n"+
            "    vec2 d=crop-abs(frame-.5)*extent;\n"+
            "    float inset=min(d.x,d.y);\n"+
            "    rgb*=inset<0.?.36:1.;\n"+
            "    rgb=mix(rgb,vec3(1.),.74*(1.-smoothstep(.45,1.5,abs(inset))));\n"+
            "  }\n"+
            // Screen-pixel distances keep guide thickness independent of source resolution.
            "  if(guides!=0){\n"+
            "    vec2 d=abs(uv-.5)*extent; float line=1e6;\n"+
            "    if((guides&1)!=0){vec2 f=abs(d-extent/6.);line=min(f.x,f.y);}\n"+
            "    if((guides&2)!=0){\n"+
            "      float diag=abs(d.x*extent.y-d.y*extent.x)/length(extent);\n"+
            "      line=min(line,min(diag,min(d.x,d.y)));\n"+
            "    }\n"+
            "    if((guides&4)!=0){float side=min(extent.x,extent.y)/4.;\n"+
            "      vec2 f=abs(mod(d+.5*side,side)-.5*side);line=min(line,min(f.x,f.y));}\n"+
            "    float t=clamp(min(extent.x,extent.y)/1300.,.55,1.25);\n"+
            "    rgb*=.66+.34*smoothstep(t,t+1.1,line);\n"+
            "    rgb=mix(rgb,vec3(1.),.63*(1.-smoothstep(t-.5,t+.45,line)));\n"+
            "  }\n"+
            "  color=vec4(rgb,1.0);\n"+
            "}\n";
    private static final String FRAGMENT=
            "#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\n"+COMMON+
            "uniform highp samplerExternalOES source;\n"+GRADE;
    private static final String REMOTE_FRAGMENT=
            "#version 300 es\n"+COMMON+
            "uniform highp sampler2D source;\n"+GRADE;
}
