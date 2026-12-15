package studio.framelut;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A USB host connection to Sony Remote. The caller owns USB permission. */
final class UsbPtp implements PtpTransport {
    // ILCE-7M5 product IDs in libgphoto2 camlibs/ptp2/library.c.
    private static final int SONY=0x054c, REMOTE_7M5=0x0f56, MTP_7M5=0x0f50;
    private final UsbPtpPackets packets;
    private final Consumer<String> diagnostic;
    private final HashSet<String> reported=new HashSet<>();

    private static final class Ports {
        final UsbInterface intf;
        UsbEndpoint in,out;
        Ports(UsbInterface intf){
            this.intf=intf;
            for(int i=0;i<intf.getEndpointCount();i++){
                UsbEndpoint endpoint=intf.getEndpoint(i);
                if(endpoint.getType()!=UsbConstants.USB_ENDPOINT_XFER_BULK||endpoint.getMaxPacketSize()<=0)continue;
                if(endpoint.getDirection()==UsbConstants.USB_DIR_IN)in=endpoint;
                else out=endpoint;
            }
        }
    }
    private static Ports find(UsbDevice device){
        if(device==null||device.getVendorId()!=SONY||device.getProductId()==MTP_7M5)return null;
        Ports primary=null,fallback=null;
        for(int i=0;i<device.getInterfaceCount();i++){
            UsbInterface intf=device.getInterface(i);
            int type=intf.getInterfaceClass();
            if(type==UsbConstants.USB_CLASS_VIDEO||type==UsbConstants.USB_CLASS_MASS_STORAGE)return null;
            if(intf.getAlternateSetting()!=0)continue;
            // Never claim an unrelated vendor-specific interface on an unknown device.
            boolean ptp=type==UsbConstants.USB_CLASS_STILL_IMAGE;
            if(!ptp&&(type!=UsbConstants.USB_CLASS_VENDOR_SPEC||device.getProductId()!=REMOTE_7M5))continue;
            Ports ports=new Ports(intf);
            if(ports.in==null||ports.out==null)continue;
            if(ptp)primary=ports;
            else fallback=ports;
        }
        return primary!=null?primary:fallback;
    }
    static boolean supports(UsbDevice device){return find(device)!=null;}
    static boolean a7m5(UsbDevice d){
        return d!=null&&d.getVendorId()==SONY&&d.getProductId()==REMOTE_7M5&&supports(d);
    }

    UsbPtp(UsbManager manager,UsbDevice device,Consumer<String> diagnostic,BooleanSupplier connected)throws IOException{
        this.diagnostic=diagnostic;
        Ports ports=find(device);
        if(ports==null)throw new IOException("请在相机 USB 菜单选择「遥控拍摄/传输」");
        UsbDeviceConnection connection=null;
        boolean opened=false;
        try{
            if(manager==null||!manager.hasPermission(device))throw new IOException("请允许 FrameLUT 访问 USB 相机");
            connection=manager.openDevice(device);
            if(connection==null)throw new IOException("无法打开 USB 相机，请重新插线并授权");
            if(!connection.claimInterface(ports.intf,true))throw new IOException("USB 相机正被占用，请关闭其他联机应用");
            diagnostic.accept("Sony Remote · 接口 "+ports.intf.getId()+" · 包长 "+ports.in.getMaxPacketSize());
            final UsbDeviceConnection usb=connection;
            packets=new UsbPtpPackets(new UsbPtpPackets.Bulk(){
                public int transfer(boolean input,byte[] bytes,int offset,int count,int timeout)throws IOException{
                    try{return usb.bulkTransfer(input?ports.in:ports.out,bytes,offset,count,timeout);}
                    catch(RuntimeException ex){throw new IOException("USB 连接已中断，请检查线缆",ex);}
                }
                public boolean canRetryRead(){
                    try{return connected.getAsBoolean()&&manager.hasPermission(device);}
                    catch(SecurityException revoked){return false;}
                }
                public void diagnostic(String message){diagnostic.accept(message);}
                public void close(){
                    try{usb.releaseInterface(ports.intf);}
                    catch(RuntimeException ignored){/* already detached */}
                    finally{usb.close();}
                }
            },ports.out.getMaxPacketSize());
            opened=true;
        }catch(SecurityException ex){throw new IOException("未获准访问 USB 相机，请重新插线并授权",ex);}
        catch(RuntimeException ex){throw new IOException("USB 相机连接失败，请断开后重试",ex);}
        finally{if(!opened&&connection!=null)connection.close();}
    }

    @Override public PtpWire.Result request(int opcode,byte[] send,int maxReceive,int...params)throws IOException{
        // One record per response type, without device IDs, object handles or file contents.
        int property=opcode==SonyHost.PROPERTY&&params.length==1?params[0]:0;
        boolean captured=(opcode==0x1008||opcode==0x1009)&&params.length==1&&params[0]==SonyHost.CAPTURE;
        long start=captured?System.nanoTime():0;
        PtpWire.Result result=packets.request(opcode,send,maxReceive,params);
        if(captured&&opcode==0x1009&&result.code==0x2001){
            diagnostic.accept("直传 JPEG · "+result.data.length+" 字节 · USB 读取 "+((System.nanoTime()-start)/1000000L)+" ms");
        }else if(reported.size()<32&&reported.add(opcode+"/"+property+"/"+captured+"/"+result.code)){
            String detail=captured?" 直传":property==0?"":" "+Integer.toHexString(property);
            if(property==SonyHost.QUALITY&&result.code==0x2001&&result.data.length>=9){
                byte[] d=result.data;
                if((d[0]&255)==0x6a&&(d[1]&255)==0xd2&&d[2]==2&&d[3]==0)detail+=" 取景画质档位 "+(d[7]&255);
            }
            diagnostic.accept(String.format(Locale.ROOT,"PTP %04X%s → %04X · %d 字节",opcode,detail,result.code,result.data.length));
        }
        return result;
    }
    // The card watcher also polls periodically. Avoid treating continuous live-view
    // notifications as new captures, which would defer card scans indefinitely.
    @Override public long eventCounter(){return 0;}
    @Override public void close(){packets.close();}
}
