package studio.framelut;

import android.content.Context;
import android.hardware.usb.*;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import com.serenegiant.usb.USBMonitor;
import com.serenegiant.usb.UVCCamera;
import com.serenegiant.usb.UVCParam;
import com.serenegiant.usb.Size;
import java.util.*;

/** USB video only. All native camera operations are serialized on a looper. */
final class UvcInput implements USBMonitor.OnDeviceConnectListener {
    interface Events {
        void mode(String format,int w,int h,int fps);
        void diagnostic(String stage);
        void failed(String reason);
    }
    static boolean supported(UsbDevice device){
        for(int i=0;i<device.getInterfaceCount();i++){
            UsbInterface it=device.getInterface(i);
            if(it.getInterfaceClass()==UsbConstants.USB_CLASS_VIDEO&&it.getInterfaceSubclass()==2)return true;
        }
        return false;
    }
    static boolean installed(){
        try{UVCCamera.getRecommendedPlatformQuirks();return true;}
        catch(LinkageError e){return false;}
    }
    private final UsbDevice device;
    private final Surface surface;
    private final int height;
    private final Events events;
    private final HandlerThread thread=new HandlerThread("FrameLUT-UVC");
    private final Handler io;
    private USBMonitor monitor;
    private UVCCamera camera;
    private volatile boolean closed,decoded;
    private volatile Size fallback;

    UvcInput(Context c,UsbDevice d,Surface s,int requested,Events listener){
        device=d;surface=s;height=requested;events=listener;
        thread.start();io=new Handler(thread.getLooper());
        Context app=c.getApplicationContext();
        io.post(()->{
            if(closed)return;
            try{
                monitor=new USBMonitor(app,this,io);
                if(!monitor.hasPermission(device)){events.failed("USB 授权已失效，请重连");return;}
                monitor.register();
                monitor.requestPermission(device);
            }catch(RuntimeException|LinkageError e){events.failed("无法启动 UVC 驱动，请重新插入设备");}
        });
    }
    public void onAttach(UsbDevice d){}
    public void onDetach(UsbDevice d){if(device.equals(d))events.failed("USB 设备已拔出");}
    public void onCancel(UsbDevice d){if(device.equals(d))events.failed("未获得 USB 使用权限");}
    public void onDeviceClose(UsbDevice d,USBMonitor.UsbControlBlock block){}
    public void onError(UsbDevice d,USBMonitor.USBException e){if(device.equals(d))events.failed("无法打开 USB 视频设备");}

    private static boolean mjpeg(Size mode){return mode.type==UVCCamera.UVC_VS_FRAME_MJPEG;}
    private static String encoding(Size mode){return mjpeg(mode)?"MJPEG":"YUY2";}
    boolean decoded(){return decoded;}
    private void start(Size mode){
        if(closed||!surface.isValid())return;
        decoded=false;
        events.mode(encoding(mode),mode.width,mode.height,mode.fps);
        camera.setPreviewDisplay(surface);
        // RGBX is already produced by the native decoder. Never retain its buffer.
        camera.setFrameCallback(frame->{
            if(!closed&&!decoded&&frame!=null&&frame.remaining()>0){
                decoded=true;
                events.diagnostic("视频已解码");
            }
        },UVCCamera.PIXEL_FORMAT_RGBX);
        camera.startPreview();
    }
    // Native startPreview returns before stream negotiation finishes. Try once
    // more only when the device offered a smaller MJPEG mode and no frames came.
    boolean retryLower(){
        Size next=fallback;
        if(next==null||closed||decoded)return false;
        fallback=null;
        return io.post(()->{
            if(closed||decoded||!surface.isValid())return;
            try{
                camera.stopPreview();
                if(closed)return;
                camera.setPreviewSize(next);
                start(next);
            }catch(RuntimeException|LinkageError e){events.failed("未能切换画质，请在机身设置 HD 720p 后重连");}
        });
    }
    public void onDeviceOpen(UsbDevice d,USBMonitor.UsbControlBlock block,boolean created){
        if(closed||!device.equals(d)||camera!=null)return;
        try{
            boolean yuy2=UvcModes.yuy2(block.getRawDescriptors());
            // Pass an explicit initial size. Without it open() probes the largest
            // mode (potentially 4K) before the app can choose a preview size.
            Size preferred=new Size(UVCCamera.UVC_VS_FRAME_MJPEG,1280,720,30,Collections.singletonList(30));
            camera=new UVCCamera(new UVCParam(preferred,UVCCamera.getRecommendedPlatformQuirks()));
            int code=camera.open(block);
            if(code!=0){events.failed("USB 视频设备打开失败 ("+code+")，请关闭其他监看应用");return;}
            List<Size> modes=new ArrayList<>();
            StringBuilder offered=new StringBuilder("相机提供");
            for(Size size:camera.getSupportedSizeList()){
                if(size.width<160||size.height<120||size.width>3840||size.height>2160)continue;
                if(offered.length()<180)offered.append(" ").append(mjpeg(size)?"MJPEG":yuy2?"YUY2":"未支持的原始格式")
                    .append(size.height).append("p/").append(size.fps);
                if(!mjpeg(size)&&(!yuy2||size.type!=UVCCamera.UVC_VS_FRAME_UNCOMPRESSED))continue;
                List<Integer> rates=new ArrayList<>();
                rates.add(size.fps);
                if(size.fpsList!=null)rates.addAll(size.fpsList);
                for(int fps:new LinkedHashSet<>(rates)){
                    if(fps>0&&fps<=60)modes.add(new Size(size.type,size.width,size.height,fps,rates));
                }
            }
            events.diagnostic(offered.toString());
            modes.sort(Comparator.comparingLong(m->UvcModes.score(height,m.height,m.fps,mjpeg(m))));
            for(Size mode:modes){
                if(closed||!surface.isValid())return;
                try{camera.setPreviewSize(mode);}catch(IllegalArgumentException unsupported){continue;}
                for(Size next:modes){
                    if(mjpeg(next)&&UvcModes.fallback(mode.height,mode.fps,next.height,next.fps)){
                        fallback=next;break;
                    }
                }
                start(mode);
                return;
            }
            events.failed("未找到可用的 MJPEG 或 YUY2，请在相机上选 HD 720p 再重连");
        }catch(RuntimeException|LinkageError e){events.failed("UVC 启动失败，请尝试 720p 并重新连接");}
    }
    void close(){
        if(closed)return;
        closed=true;
        io.post(()->{
            try{if(camera!=null)camera.destroy(true);}
            finally{
                try{if(monitor!=null)monitor.destroy();}
                finally{thread.quitSafely();}
            }
        });
    }
}
