package studio.framelut;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Read-only live view over Sony's PC Remote USB session. Never a captured image. */
final class SonyLive {
    interface Sink {
        boolean accepting();
        void frame(byte[] container,int offset,int length);
        void noFrame(String reason);
        default void information(SonyInfo info){}
        default void diagnostic(String message){}
    }
    private final PtpTransport wire;
    private final Sink sink;
    static final int HANDLE=0xffffc002, LIMIT=4*1024*1024;
    private static final long FAST=TimeUnit.SECONDS.toNanos(1)/60;
    private long period=FAST;
    private int early;
    private int misses;
    private boolean probe=true;
    private long next=System.nanoTime(),unavailableSince,lastGood;
    private boolean reported;
    private boolean telemetry;
    private int infoFailures;
    private long infoDue;
    SonyLive(PtpTransport wire,Sink sink){this.wire=wire;this.sink=sink;}
    void readInfo(boolean supported){
        telemetry=supported;infoDue=System.nanoTime();
        if(!supported)sink.diagnostic("机身未声明批量参数读取");
    }
    private void refreshInfo()throws IOException{
        PtpWire.Result r=wire.request(SonyInfo.ALL,null,2*1024*1024,0);
        if(r.code==0x2001){
            try{
                SonyInfo info=SonyInfo.parse(r.data);
                sink.information(info);infoFailures=0;
            }catch(IOException malformed){
                if(++infoFailures>=2){
                    telemetry=false;sink.diagnostic("参数格式不支持，已暂停参数读取 · "+r.data.length+" 字节");
                }
            }
        }else if(r.code!=0x2019&&r.code!=0x200f){
            telemetry=false;sink.diagnostic("机身暂不支持读取参数 · "+Integer.toHexString(r.code));
        }
        infoDue=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(300);
    }

    static int start(byte[] data){
        if(data.length<5||data.length>LIMIT)return -1;
        int offset=(data[0]&255)|((data[1]&255)<<8)|((data[2]&255)<<16)|(data[3]<<24);
        if(jpeg(data,offset))return offset;
        int max=Math.min(data.length-3,65536);
        for(int i=0;i<=max;i++)if(jpeg(data,i))return i;
        return -1;
    }
    private static boolean jpeg(byte[] d,int off){
        return off>=0&&off<=d.length-3&&d[off]==-1&&d[off+1]==-40&&d[off+2]==-1;
    }
    static int length(byte[] data,int offset){
        if(!jpeg(data,offset))return 0;
        int end=data.length;
        // Metadata can contain the same bytes as the JPEG end marker.
        if(offset>=16){
            int meta=(data[8]&255)|((data[9]&255)<<8)|((data[10]&255)<<16)|(data[11]<<24);
            int count=(data[12]&255)|((data[13]&255)<<8)|((data[14]&255)<<16)|(data[15]<<24);
            if(meta>offset+4&&count>0&&meta<=data.length-count)end=meta;
        }
        for(int i=end-1;i>offset+3;i--)
            if(data[i-1]==-1&&data[i]==-39)return i+1-offset;
        return 0;
    }
    private void missed(int code){
        long now=System.nanoTime();
        if(++misses==1)unavailableSince=now;
        // Keep the fast path for cameras that can supply it. Repeated early
        // misses on A7M5 indicate its 30 fps cadence. Approach the next frame
        // just before it is ready, instead of repeatedly asking in between.
        if(code==0x200f&&misses==1&&lastGood!=0&&now-lastGood<TimeUnit.MILLISECONDS.toNanos(29)
                &&++early>=3)period=TimeUnit.MILLISECONDS.toNanos(32);
        if(!reported&&now-unavailableSince>=TimeUnit.SECONDS.toNanos(4)){
            reported=true;
            sink.noFrame("取景暂停 · 请回到拍摄画面 ("+Integer.toHexString(code)+")");
        }
        // During an exposure or before the next frame the camera may briefly
        // return AccessDenied or DeviceBusy. Keep servicing queued JPEGs.
        int delay=reported?250:misses>=8?65:code==0x200f?(misses<=3?2:8):28;
        next=now+TimeUnit.MILLISECONDS.toNanos(delay);
    }
    void tick()throws IOException,InterruptedException{
        long now=System.nanoTime(),remain=next-now;
        if(telemetry&&now>=infoDue&&sink.accepting()&&(remain>8000000L||now-infoDue>200000000L)){
            refreshInfo();return;
        }
        if(remain>0||!sink.accepting()){
            TimeUnit.NANOSECONDS.sleep(remain>0?Math.min(remain,40000000L):2000000L);return;
        }
        next=(now-next>period?now:next)+period;
        if(probe){
            PtpWire.Result info=wire.request(0x1008,null,65536,HANDLE);
            if(info.code==0x2019||info.code==0x2009){missed(info.code);return;}
            probe=false;
        }
        PtpWire.Result result=wire.request(0x1009,null,LIMIT,HANDLE);
        if(result.code!=0x2001){probe=true;missed(result.code);return;}
        int off=start(result.data),len=length(result.data,off);
        if(len==0){probe=true;missed(0);return;}
        misses=0;reported=false;lastGood=now;
        sink.frame(result.data,off,len);
    }
}
