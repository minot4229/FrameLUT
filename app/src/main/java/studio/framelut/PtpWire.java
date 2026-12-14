package studio.framelut;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/** PTP/IP transport only. Socket routing, timeouts, access approval and session policy belong to the caller. */
public final class PtpWire implements Closeable {
    public interface Pipe extends Closeable {
        InputStream input() throws IOException;
        OutputStream output() throws IOException;
    }
    public interface Factory { Pipe open() throws IOException; }
    public static final class Result {
        public final int code;
        public final int[] params;
        public final byte[] data;
        private Result(int code,int[] params,byte[] data){
            this.code=code; this.params=params; this.data=data;
        }
    }

    private static final int MAX=64*1024*1024, CHUNK=64*1024;
    private static final int INIT=1, ACK=2, OPEN_EVENT=3, EVENT_ACK=4, REJECT=5,
        OP=6, RESPONSE=7, EVENT=8, START=9, DATA=10, CANCEL=11, END=12, PING=13, PONG=14;
    private static final byte[] EMPTY=new byte[0];
    private final AtomicLong events=new AtomicLong();
    private final Object transactionLock=new Object();
    private final Channel cmd, event;
    private final Thread reader;
    private volatile boolean closed;
    private int nextId;

    private static ByteBuffer le(int size){
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static void check(boolean ok,String message)throws IOException{
        if(!ok)throw new IOException("PTP/IP: "+message);
    }
    private static void release(Closeable resource){
        if(resource!=null)try{resource.close();}catch(IOException ignored){}
    }
    private static final class Channel implements Closeable {
        final Pipe pipe;
        final DataInputStream input;
        final OutputStream output;
        final ByteBuffer header=le(8);
        int remaining;
        Channel(Factory factory)throws IOException{
            pipe=factory.open();
            try{
                input=new DataInputStream(pipe.input());
                output=pipe.output();
            }catch(IOException|RuntimeException e){release(pipe);throw e;}
        }
        @Override public void close(){release(pipe);}
        void write(int type,ByteBuffer body)throws IOException{
            write(type,body,EMPTY,0,0);
        }
        void write(int type,ByteBuffer body,byte[] extra,int offset,int count)throws IOException{
            output.write(le(8).putInt(8+body.position()+count).putInt(type).array());
            output.write(body.array(),0,body.position());
            if(count>0)output.write(extra,offset,count);
            output.flush();
        }
        // A quiet event stream can time out indefinitely. Never retry midway through a header.
        int readType(boolean idleAllowed)throws IOException{
            for(;;){
                int first;
                try{first=input.read();}
                catch(SocketTimeoutException timeout){if(idleAllowed)continue;throw timeout;}
                if(first<0)throw new EOFException("PTP/IP: connection closed");
                header.array()[0]=(byte)first;
                input.readFully(header.array(),1,7);
                int size=header.getInt(0), type=header.getInt(4);
                check(size>=8&&size<=MAX+12,"invalid packet size");
                remaining=size-8;
                if(type!=PING&&type!=PONG)return type;
                check(remaining==0,"invalid probe");
                if(type==PING)write(PONG,le(0));
            }
        }
        ByteBuffer control(int min,int max)throws IOException{
            check(remaining>=min&&remaining<=max,"invalid control length");
            ByteBuffer b=le(remaining);
            input.readFully(b.array());
            return b;
        }
        ByteBuffer ack(int expected,int min,int max)throws IOException{
            int type=readType(false);
            if(type==REJECT)throw new IOException("PTP/IP: InitFail "+control(4,4).getInt());
            check(type==expected,"unexpected handshake packet "+type);
            return control(min,max);
        }
    }

    public PtpWire(Factory f,byte[] guid)throws IOException{
        if(guid==null||guid.length!=16)throw new IllegalArgumentException("Expected 16-byte GUID");
        Channel c=null,e=null;
        try{
            c=new Channel(f);
            byte[] name="FrameLUT\0".getBytes(StandardCharsets.UTF_16LE);
            c.write(INIT,le(20+name.length).put(guid).put(name).putInt(0x00010000));
            int connection=c.ack(ACK,4,4096).getInt();
            e=new Channel(f);
            e.write(OPEN_EVENT,le(4).putInt(connection));
            e.ack(EVENT_ACK,0,0);
            cmd=c;event=e;
            reader=new Thread(this::drainEvents,"FrameLUT-PTP-events");
            reader.setDaemon(true);
            reader.start();
        }catch(IOException|RuntimeException ex){release(e);release(c);throw ex;}
    }

    public long eventCounter(){return events.get();}
    private void drainEvents(){
        try{
            while(!closed){
                int type=event.readType(true);
                check(type==EVENT,"unexpected event packet");
                int code=event.control(6,4096).getShort()&0xffff;
                // Property changes (notably Sony C203) can arrive continually while focusing.
                switch(code){
                    case 0x4002: // ObjectAdded
                    case 0x400d: // CaptureComplete
                    case 0xc240: // Contents changed, may also be a deletion
                    case 0xc201: // Sony ObjectAdded
                    case 0xc206: // Sony CapturedEvent
                    case 0xc20d: // Sony ContentsTransferEvent
                        events.incrementAndGet();break;
                    default: break;
                }
            }
        }catch(IOException ignored){
            // Do not invalidate a live command channel. Callers also poll the object list.
        }finally{release(event);}
    }

    public Result request(int opcode,byte[] send,int maxReceive,int...params)throws IOException{
        if(opcode<0||opcode>0xffff||params==null||params.length>5||maxReceive<0||
                (send!=null&&(send.length>MAX||maxReceive!=0)))
            throw new IllegalArgumentException("Invalid PTP request");
        synchronized(transactionLock){
            check(!closed,"closed");
            int id=opcode==0x1002?0:nextId;
            try{
                ByteBuffer op=le(10+params.length*4);
                op.putInt(send==null?1:2).putShort((short)opcode).putInt(id);
                for(int parameter:params)op.putInt(parameter);
                cmd.write(OP,op);
                if(send!=null){
                    cmd.write(START,le(12).putInt(id).putLong(send.length));
                    int pos=0;
                    while(send.length-pos>CHUNK){
                        cmd.write(DATA,le(4).putInt(id),send,pos,CHUNK);
                        pos+=CHUNK;
                    }
                    cmd.write(END,le(4).putInt(id),send,pos,send.length-pos);
                }
                Result response=receive(id,Math.min(MAX,maxReceive));
                if(opcode==0x1002)nextId=(response.code==0x2001||response.code==0x201e)?1:0;
                else if(opcode==0x1003&&response.code==0x2001)nextId=0;
                else if(!(opcode==0x1001&&id==0))nextId=(id==-1?1:id+1);
                return response;
            }catch(IOException ex){
                // A broken frame or incomplete transfer cannot be reused for the next transaction.
                close();throw ex;
            }
        }
    }
    private Result receive(int id,int limit)throws IOException{
        byte[] bytes=EMPTY;
        boolean started=false,ended=false,unknown=false;
        int used=0;
        for(;;){
            int type=cmd.readType(false);
            if(type==RESPONSE){
                ByteBuffer b=cmd.control(6,26);
                int code=b.getShort()&0xffff;
                check(b.getInt()==id&&b.remaining()%4==0,"response transaction mismatch");
                int[] args=new int[b.remaining()/4];
                for(int n=0;n<args.length;n++)args[n]=b.getInt();
                if(code!=0x2001)return new Result(code,args,EMPTY);
                check(!started||ended,"missing end of data");
                return new Result(code,args,used==bytes.length?bytes:Arrays.copyOf(bytes,used));
            }
            if(type==START){
                check(!started&&limit>0,"unexpected data phase");
                ByteBuffer b=cmd.control(12,12);
                check(b.getInt()==id,"start transaction mismatch");
                long length=b.getLong();
                unknown=length==-1L;
                check(unknown||length>=0&&length<=limit,"data exceeds limit");
                if(!unknown)bytes=new byte[(int)length];
                started=true;
            }else if(type==DATA||type==END){
                check(started&&!ended&&cmd.remaining>=4,"bad data sequence");
                check(Integer.reverseBytes(cmd.input.readInt())==id,"data transaction mismatch");
                int count=cmd.remaining-4;
                check(count<=limit-used,"data exceeds limit");
                if(unknown&&used+count>bytes.length){
                    int capacity=Math.max(used+count,Math.max(8192,bytes.length*2));
                    bytes=Arrays.copyOf(bytes,Math.min(limit,capacity));
                }
                check(count<=bytes.length-used,"data exceeds announced size");
                cmd.input.readFully(bytes,used,count);
                used+=count;
                ended=type==END;
                check(!ended||unknown||used==bytes.length,"incomplete data");
            }else if(type==CANCEL){
                throw new IOException("PTP/IP: transfer cancelled");
            }else throw new IOException("PTP/IP: unexpected packet "+type);
        }
    }

    @Override public void close(){
        closed=true;
        // Never wait for the transaction monitor while its owner is inside a socket read.
        release(cmd);release(event);reader.interrupt();
    }
}
