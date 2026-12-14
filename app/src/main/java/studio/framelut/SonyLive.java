package studio.framelut;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Read-only live view over Sony's PC Remote USB session. Never a captured image. */
final class SonyLive {
    interface Sink {
        boolean accepting();
        void frame(byte[] container,int offset,int length);
        void noFrame(String reason);
    }
    private final PtpTransport wire;
    private final Sink sink;
    static final int HANDLE=0xffffc002, LIMIT=4*1024*1024;
    private int misses;
    private boolean probe=true;
    private long next;
    SonyLive(PtpTransport wire,Sink sink){this.wire=wire;this.sink=sink;}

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
        for(int i=data.length-1;i>offset+3;i--)
            if(data[i-1]==-1&&data[i]==-39)return i+1-offset;
        return 0;
    }
    private static long clock(){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());}
    private void missed(int code){
        if(++misses==12)sink.noFrame("未收到取景帧 · 请回到拍摄画面 ("+Integer.toHexString(code)+")");
        next=clock()+(misses<12?100:800);
    }
    void tick()throws IOException,InterruptedException{
        long remain=next-clock();
        if(remain>0||!sink.accepting()){
            Thread.sleep(remain>0?Math.min(remain,40):8);return;
        }
        next=clock()+33;
        if(probe){
            PtpWire.Result info=wire.request(0x1008,null,65536,HANDLE);
            if(info.code==0x2019||info.code==0x2009){missed(info.code);return;}
            probe=false;
        }
        PtpWire.Result result=wire.request(0x1009,null,LIMIT,HANDLE);
        if(result.code!=0x2001){probe=true;missed(result.code);return;}
        int off=start(result.data),len=length(result.data,off);
        if(len==0){probe=true;missed(0);return;}
        misses=0;
        sink.frame(result.data,off,len);
    }
}
