package studio.framelut;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import java.io.IOException;

/** A USB host connection to Sony Remote. The caller owns USB permission. */
final class UsbPtp implements PtpTransport {
    // ILCE-7M5 product IDs in libgphoto2 camlibs/ptp2/library.c.
    private static final int SONY=0x054c, REMOTE_7M5=0x0f56, MTP_7M5=0x0f50;
    private final UsbPtpPackets packets;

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

    UsbPtp(UsbManager manager,UsbDevice device)throws IOException{
        Ports ports=find(device);
        if(ports==null)throw new IOException("请在相机 USB 菜单选择「遥控拍摄/传输」");
        UsbDeviceConnection connection=null;
        boolean opened=false;
        try{
            if(manager==null||!manager.hasPermission(device))throw new IOException("请允许 FrameLUT 访问 USB 相机");
            connection=manager.openDevice(device);
            if(connection==null)throw new IOException("无法打开 USB 相机，请重新插线并授权");
            if(!connection.claimInterface(ports.intf,true))throw new IOException("USB 相机正被占用，请关闭其他联机应用");
            final UsbDeviceConnection usb=connection;
            packets=new UsbPtpPackets(new UsbPtpPackets.Bulk(){
                public int transfer(boolean input,byte[] bytes,int offset,int count,int timeout)throws IOException{
                    try{return usb.bulkTransfer(input?ports.in:ports.out,bytes,offset,count,timeout);}
                    catch(RuntimeException ex){throw new IOException("USB 连接已中断，请检查线缆",ex);}
                }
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
        return packets.request(opcode,send,maxReceive,params);
    }
    // The card watcher also polls periodically. Avoid treating continuous live-view
    // notifications as new captures, which would defer card scans indefinitely.
    @Override public long eventCounter(){return 0;}
    @Override public void close(){packets.close();}
}
