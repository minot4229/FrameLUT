package studio.framelut;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** PTP USB containers. One command, optional data phase, then one response. */
final class UsbPtpPackets {
    interface Bulk {
        int transfer(boolean input,byte[] bytes,int offset,int count,int timeoutMs) throws IOException;
        boolean canRetryRead();
        default void diagnostic(String message){}
        void close();
    }
    private static final int HEADER=12, CHUNK=16384, LARGE_READ=256*1024, LIMIT=64*1024*1024;
    private static final int TRANSFER_MS=4000, RETRY_MS=1000;
    private static final int COMMAND=1, DATA=2, RESPONSE=3;
    private static final byte[] EMPTY=new byte[0];
    private final Bulk io;
    private final int outputPacket;
    private final Object serial=new Object();
    private final byte[] buffer=new byte[CHUNK];
    private final ByteBuffer header=le(HEADER);
    private int position,available,nextId;
    private int readBlock;
    private boolean retryStill;
    private long start;
    private volatile boolean closed;
    private boolean active;

    UsbPtpPackets(Bulk io,int outputPacket){
        this.io=io;this.outputPacket=outputPacket;
    }

    private static ByteBuffer le(int size){
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static ByteBuffer packet(int allocation,int length,int type,int code,int tx){
        return le(allocation).putInt(length).putShort((short)type).putShort((short)code).putInt(tx);
    }
    private static void check(boolean valid,String message)throws IOException{
        if(!valid)throw new IOException("USB PTP · "+message);
    }
    private int transfer(boolean input,byte[] bytes,int offset,int count,int timeout)throws IOException{
        check(!closed,"连接已关闭");
        long left=30000-(System.nanoTime()-start)/1000000L;
        check(left>0,"传输超时，请检查相机和线缆");
        int done=io.transfer(input,bytes,offset,count,(int)Math.min(left,timeout));
        check(!closed,"连接已关闭");
        check(done<=count&&(input||done>=0),input?"读取长度无效":"无法向相机发出请求");
        return done;
    }
    private void write(byte[] data,int offset)throws IOException{
        while(offset<data.length){
            int done=transfer(false,data,offset,Math.min(CHUNK,data.length-offset),TRANSFER_MS);
            check(done>0,"写入中断");
            offset+=done;
        }
    }
    private void sendData(int code,int tx,byte[] data)throws IOException{
        int length=HEADER+data.length, first=Math.min(length,CHUNK);
        ByteBuffer initial=packet(first,length,DATA,code,tx);
        initial.put(data,0,first-HEADER);
        write(initial.array(),0);
        write(data,first-HEADER);
        if(length%outputPacket==0)transfer(false,initial.array(),0,0,TRANSFER_MS);
    }
    private int input(byte[] array,int offset,int size,String phase,int pos,int total)throws IOException{
        int timeout=TRANSFER_MS,empty=0;
        for(;;){
            int n=transfer(true,array,offset,size,timeout);
            if(n>0)return n;
            if(n==0){
                check(++empty<=3,"相机连续返回空包");
                continue;
            }
            // One extra IN within this GetObject, never another command. A failed
            // transfer may have consumed bytes: require the original length and
            // matching response before returning anything to the JPEG validator.
            long elapsed=(System.nanoTime()-start)/1000000L;
            boolean retry=retryStill&&elapsed<TRANSFER_MS&&!Thread.currentThread().isInterrupted()&&io.canRetryRead();
            io.diagnostic("USB PTP · "+phase+" "+pos+"/"+total+" · 请求 "+size+" · 返回 "+n+
                    " · "+elapsed+" ms"+(retry?" · 切换 16 KiB 续读":" · 停止读取"));
            check(retry,"读取失败，请检查 USB 连接与遥控拍摄模式");
            retryStill=false;
            readBlock=CHUNK;
            size=Math.min(size,CHUNK);
            timeout=RETRY_MS;
        }
    }
    // A USB transfer can end after the header, within its body, at a zero-length
    // terminator, or include bytes from the following response. Preserve surplus.
    private void read(byte[] target,String phase)throws IOException{
        int pos=0;
        while(pos<target.length){
            if(position==available){
                // Header already validated. Read complete blocks straight into
                // the image; keep the small buffer for the last block + response.
                if(target.length-pos>=readBlock){
                    pos+=input(target,pos,readBlock,phase,pos,target.length);
                    continue;
                }
                available=input(buffer,0,buffer.length,phase,pos,target.length);
                position=0;
            }
            int count=Math.min(available-position,target.length-pos);
            System.arraycopy(buffer,position,target,pos,count);
            position+=count;pos+=count;
        }
    }
    private PtpWire.Result receive(int op,int tx,int maxReceive,boolean sending)throws IOException{
        byte[] data=null;
        for(;;){
            read(header.array(),data==null?"首包":"响应头");
            int length=header.getInt(0),type=header.getShort(4)&65535,code=header.getShort(6)&65535;
            check(length>=HEADER&&length<=LIMIT+HEADER,"数据包长度无效");
            check(header.getInt(8)==tx,"相机响应序号不匹配");
            int size=length-HEADER;
            if(type==DATA){
                check(!sending&&data==null&&code==op,"数据包与请求不匹配");
                check(size<=maxReceive,"返回内容超出读取上限");
                data=new byte[size];read(data,"数据");
                continue;
            }
            check(type==RESPONSE&&size<=20&&size%4==0,"响应格式无效");
            ByteBuffer args=le(size);
            read(args.array(),"响应参数");
            int[] params=new int[size/4];
            for(int i=0;i<params.length;i++)params[i]=args.getInt();
            check(position==available,"响应结束后有多余数据");
            return new PtpWire.Result(code,params,data==null?EMPTY:data);
        }
    }
    PtpWire.Result request(int opcode,byte[] send,int maxReceive,int...params)throws IOException{
        if(opcode<0||opcode>65535||params==null||params.length>5||maxReceive<0||
                (send!=null&&(send.length>LIMIT||maxReceive!=0)))
            throw new IllegalArgumentException("Invalid USB PTP request");
        synchronized(serial){
            synchronized(this){
                check(!closed,"连接已关闭");
                active=true;
            }
            try{
                start=System.nanoTime();
                readBlock=LARGE_READ;
                retryStill=opcode==0x1009&&send==null&&params.length==1&&params[0]==SonyHost.CAPTURE;
                int id=opcode==0x1002?0:nextId;
                int length=HEADER+4*params.length;
                ByteBuffer cmd=packet(length,length,COMMAND,opcode,id);
                for(int param:params)cmd.putInt(param);
                write(cmd.array(),0);
                if(send!=null)sendData(opcode,id,send);
                PtpWire.Result result=receive(opcode,id,maxReceive,send!=null);
                if(opcode==0x1002)nextId=(result.code==0x2001||result.code==0x201e)?1:0;
                else if(opcode==0x1003&&result.code==0x2001)nextId=0;
                else if(!(opcode==0x1001&&id==0))nextId=(id==-1?1:id+1);
                return result;
            }catch(IOException ex){
                // Framing is lost after an incomplete transfer. Never replay a command.
                close();throw new IOException(ex.getMessage()+" (0x"+Integer.toHexString(opcode)+")",ex);
            }catch(RuntimeException ex){
                close();throw ex;
            }finally{
                boolean release;
                synchronized(this){active=false;release=closed;}
                if(release)io.close();
            }
        }
    }
    void close(){
        // Do not race Android's native bulkTransfer with releaseInterface. A stop
        // returns immediately and the worker releases after its bounded transfer.
        synchronized(this){
            if(closed)return;
            closed=true;
            if(active)return;
        }
        io.close();
    }
}
