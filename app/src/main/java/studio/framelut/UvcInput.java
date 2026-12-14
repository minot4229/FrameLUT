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
        void mode(int w,int h,int fps);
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
    private volatile boolean closed;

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

    // Prefer the requested height at 30 fps. Only negotiate modes the device declared.
    private long score(Size mode){
        int h=mode.height;
        return (h>height?100000000L:0L)+(mode.fps<24?10000000L:0L)
            +10000L*Math.abs(height-h)+100L*Math.abs(mode.fps-30)
            +(mode.type==UVCCamera.UVC_VS_FRAME_MJPEG?0:10);
    }
    public void onDeviceOpen(UsbDevice d,USBMonitor.UsbControlBlock block,boolean created){
        if(closed||!device.equals(d)||camera!=null)return;
        try{
            camera=new UVCCamera(new UVCParam(null,UVCCamera.getRecommendedPlatformQuirks()));
            if(camera.open(block)!=0){events.failed("USB 视频设备被占用，或未进入串流模式");return;}
            List<Size> modes=new ArrayList<>();
            for(Size size:camera.getSupportedSizeList()){
                if(size.width<160||size.height<120||size.width>3840||size.height>2160)continue;
                if(size.type!=UVCCamera.UVC_VS_FRAME_MJPEG&&size.type!=UVCCamera.UVC_VS_FRAME_UNCOMPRESSED)continue;
                List<Integer> rates=new ArrayList<>();
                rates.add(size.fps);
                if(size.fpsList!=null)rates.addAll(size.fpsList);
                for(int fps:new LinkedHashSet<>(rates)){
                    if(fps>0&&fps<=60)modes.add(new Size(size.type,size.width,size.height,fps,rates));
                }
            }
            modes.sort(Comparator.comparingLong(this::score));
            for(Size mode:modes){
                if(closed||!surface.isValid())return;
                try{camera.setPreviewSize(mode);}catch(IllegalArgumentException unsupported){continue;}
                events.mode(mode.width,mode.height,mode.fps);
                camera.setPreviewDisplay(surface);
                camera.startPreview();
                return;
            }
            events.failed("未找到可用的 MJPEG 或 YUY2 模式，请降低机身输出分辨率");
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
