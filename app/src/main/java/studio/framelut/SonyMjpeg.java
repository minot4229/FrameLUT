package studio.framelut;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Descriptor, probe/commit and bulk payload handling, independent of Android. */
final class SonyMjpeg {
    private static int u16(byte[] b,int p){return (b[p]&255)|((b[p+1]&255)<<8);}
    private static int i32(byte[] b,int p){return u16(b,p)|(u16(b,p+2)<<16);}
    private static void put32(byte[] b,int p,int n){
        for(int k=0;k<4;k++)b[p+k]=(byte)(n>>>(k*8));
    }
    static final class Mode {
        final int format,frame,width,height,interval,controlLength;
        Mode(int format,int frame,int width,int height,int interval,int controlLength){
            this.format=format;this.frame=frame;this.width=width;this.height=height;
            this.interval=interval;this.controlLength=controlLength;
        }
        int fps(){return Math.round(10000000f/interval);}
    }

    // VideoControl HEADER gives bcdUVC. Format/frame indices are local to a
    // VideoStreaming interface. Never infer indices or frame rates from the UI.
    static Mode select(byte[] raw,int streamId,int target){
        int length=26,format=0;
        boolean control=false,stream=false;
        Mode best=null;
        long score=Long.MAX_VALUE;
        for(int p=0;raw!=null&&p<raw.length;){
            int size=raw[p]&255;
            if(size<2||size>raw.length-p)return null;
            int type=raw[p+1]&255;
            if(type==4){
                boolean video=size>=9&&raw[p+5]==14;
                control=video&&raw[p+6]==1;
                stream=video&&raw[p+6]==2&&(raw[p+2]&255)==streamId&&raw[p+3]==0;
                format=0;
            }else if(type==0x24&&size>=3){
                int sub=raw[p+2]&255;
                if(control&&sub==1&&size>=5){
                    int version=u16(raw,p+3);
                    length=version>=0x150?48:version>=0x110?34:26;
                }else if(stream&&sub==6&&size>=11){
                    format=raw[p+3]&255;
                }else if(stream&&format!=0&&sub==7&&size>=26){
                    int index=raw[p+3]&255,w=u16(raw,p+5),h=u16(raw,p+7),count=raw[p+25]&255;
                    if(index>0&&w>=160&&w<=3840&&h>=120&&h<=2160&&26+4*count<=size){
                        for(int i=0;i<Math.max(1,count);i++){
                            int interval=i32(raw,p+(count==0?21:26+4*i));
                            if(interval<166666||interval>10000000)continue;
                            Mode candidate=new Mode(format,index,w,h,interval,length);
                            long rank=UvcModes.score(target,h,candidate.fps(),true);
                            if(rank<score){score=rank;best=candidate;}
                        }
                    }
                }else if(stream&&sub!=7)format=0;
            }
            p+=size;
        }
        return best;
    }
    interface Control {
        int transfer(int request,int selector,byte[] params);
    }
    static byte[] negotiate(Mode mode,Control io)throws IOException{
        final int SET_CUR=1,GET_CUR=0x81,GET_LEN=0x85,PROBE=1,COMMIT=2;
        byte[] size=new byte[2];
        int len=io.transfer(GET_LEN,PROBE,size)==2?u16(size,0):0;
        if(len!=26&&len!=34&&len!=48)len=mode.controlLength;
        byte[] offer=new byte[len];
        offer[0]=1;offer[2]=(byte)mode.format;offer[3]=(byte)mode.frame;
        put32(offer,4,mode.interval);
        int n=io.transfer(SET_CUR,PROBE,offer);
        if(n!=len)throw new IOException("UVC 提议失败 "+n+"/"+len);
        byte[] answer=new byte[len];
        n=io.transfer(GET_CUR,PROBE,answer);
        if(n!=26&&n!=34&&n!=48||n>len)throw new IOException("UVC 读取协商结果失败 "+n+"/"+len);
        if(n!=len)answer=Arrays.copyOf(answer,n);
        if((answer[2]&255)!=mode.format||(answer[3]&255)!=mode.frame)
            throw new IOException("机身未接受 MJPEG，请在机身选 HD 720p 后重连");
        // Keep the camera's complete negotiated block. USB read chunk size and
        // dwMaxPayloadTransferSize are different quantities.
        n=io.transfer(SET_CUR,COMMIT,answer);
        if(n!=answer.length)throw new IOException("UVC 启动提交失败 "+n+"/"+answer.length);
        return answer;
    }
    static long payload(byte[] reply){return i32(reply,22)&0xffffffffL;}
    static int fps(byte[] reply,Mode mode){
        int interval=i32(reply,4);
        return interval>0?Math.round(10000000f/interval):mode.fps();
    }

    /** A payload can span many USB reads. Only its first read has a UVC header. */
    static final class Frames {
        private static final int LIMIT=16*1024*1024;
        private final long maxPayload;
        // The reader owns this buffer until a complete frame is submitted.
        // Swap with a free buffer before appending the next USB packet.
        byte[] jpeg=new byte[256*1024];
        private int used,fid=-1;
        private long inPayload;
        private boolean drop,eof;
        int invalid;
        Frames(long maxPayload){this.maxPayload=maxPayload>2?maxPayload:0xffffffffL;}
        int request(int chunk){return (int)Math.min(chunk,maxPayload-inPayload);}
        void reset(){inPayload=0;used=0;fid=-1;drop=false;eof=false;}
        int read(ByteBuffer bytes,int n,int requested){
            if(n<0||n>bytes.limit()||n>requested||requested<=0){reset();invalid++;return 0;}
            if(n==0&&inPayload==0)return 0;
            int offset=0;
            if(inPayload==0){
                int header=n<2?0:bytes.get(0)&255;
                if(header<2||header>n){
                    invalid++;drop=true;used=0;offset=n;
                }else{
                    int flags=bytes.get(1)&255;
                    offset=header;
                    if((flags&1)!=fid||(n>=header+2&&bytes.get(header)==-1&&bytes.get(header+1)==-40)){
                        fid=flags&1;used=0;drop=false;
                    }
                    eof=(flags&2)!=0;
                    if((flags&0x40)!=0){drop=true;invalid++;}
                }
            }
            inPayload+=n;
            int length=n-offset;
            if(!drop&&length>LIMIT-used){drop=true;invalid++;}
            if(!drop&&length>0){
                if(used+length>jpeg.length)jpeg=Arrays.copyOf(jpeg,Math.max(used+length,Math.min(LIMIT,jpeg.length*2)));
                bytes.position(offset);
                bytes.get(jpeg,used,length);
                used+=length;
            }
            if(n==requested&&inPayload<maxPayload)return 0;
            inPayload=0;
            if(!eof&&(used<4||jpeg[used-2]!=-1||jpeg[used-1]!=-39))return 0;
            int end=used;
            while(end>=4&&(jpeg[end-2]!=-1||jpeg[end-1]!=-39))end--;
            boolean valid=!drop&&end>=4&&jpeg[0]==-1&&jpeg[1]==-40;
            if(!valid&&used!=0)invalid++;
            reset();
            return valid?end:0;
        }
    }
}
