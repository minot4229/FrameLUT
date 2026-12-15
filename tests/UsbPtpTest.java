package studio.framelut;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class UsbPtpTest {
    private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static ByteBuffer le(int n){return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);}
    private static byte[] packet(int kind,int opcode,int id,byte[] data){
        return le(12+data.length).putInt(12+data.length).putShort((short)kind)
            .putShort((short)opcode).putInt(id).put(data).array();
    }
    private static byte[] words(int...values){
        ByteBuffer b=le(4*values.length);
        for(int value:values)b.putInt(value);
        return b.array();
    }
    private static byte[] response(int code,int id,int...params){return packet(3,code,id,words(params));}
    private static byte[] join(byte[] a,byte[] b){
        byte[] both=Arrays.copyOf(a,a.length+b.length);
        System.arraycopy(b,0,both,a.length,b.length);return both;
    }
    private static class Cable implements UsbPtpPackets.Bulk {
        final ArrayDeque<byte[]> in=new ArrayDeque<>();
        final ByteArrayOutputStream out=new ByteArrayOutputStream();
        int closeCount,terminators;
        int maxWrite=16384;
        byte[] expect() {byte[] bytes=out.toByteArray();out.reset();return bytes;}
        @Override public void close(){closeCount++;}
        @Override public boolean canRetryRead(){return true;}
        @Override public int transfer(boolean input,byte[] data,int pos,int count,int timeout)throws IOException{
            check(timeout>0&&timeout<=4000,"unbounded USB transfer");
            if(input){
                if(in.isEmpty())return -1;
                byte[] part=in.remove();
                check(part.length<=count,"short read buffer");
                System.arraycopy(part,0,data,pos,part.length);
                return part.length;
            }
            if(count==0)terminators++;
            int sent=Math.min(maxWrite,count);
            out.write(data,pos,sent);
            return sent;
        }
    }
    private static void session()throws Exception{
        Cable pipe=new Cable();pipe.maxWrite=7;
        UsbPtpPackets p=new UsbPtpPackets(pipe,512);
        byte[] info=packet(2,0x1001,0,new byte[]{3,4,5,6});
        pipe.in.add(Arrays.copyOf(info,3));
        pipe.in.add(Arrays.copyOfRange(info,3,12));
        pipe.in.add(join(Arrays.copyOfRange(info,12,info.length),response(0x2001,0,0x1234)));
        PtpWire.Result result=p.request(0x1001,null,4);
        check(Arrays.equals(result.data,new byte[]{3,4,5,6})&&result.params[0]==0x1234,"split device info");
        check(Arrays.equals(pipe.expect(),packet(1,0x1001,0,words())),"device info command");
        pipe.in.add(response(0x2001,0));
        p.request(0x1002,null,0,1);
        check(Arrays.equals(pipe.expect(),packet(1,0x1002,0,words(1))),"session id");
        pipe.in.add(response(0x2019,1));
        check(p.request(0x1009,null,8192,0xffffc002).code==0x2019,"busy");
        check(Arrays.equals(pipe.expect(),packet(1,0x1009,1,words(0xffffc002))),"live-view request");
        byte[] jpeg=new byte[49152-12];
        for(int i=0;i<jpeg.length;i++)jpeg[i]=(byte)(i*11);
        byte[] body=packet(2,0x923d,2,jpeg);
        for(int i=0;i<body.length;i+=16384)pipe.in.add(Arrays.copyOfRange(body,i,i+16384));
        pipe.in.add(new byte[0]);pipe.in.add(response(0x2001,2));
        int[] args={1,-1,0,0,0x80000100};
        check(Arrays.equals(p.request(0x923d,null,jpeg.length,args).data,jpeg),"large read and zero-length terminator");
        check(Arrays.equals(pipe.expect(),packet(1,0x923d,2,words(args))),"five-parameter command");
        pipe.in.add(response(0x2001,3));
        p.request(0x9100,jpeg,0,3);
        check(Arrays.equals(pipe.expect(),join(packet(1,0x9100,3,words(3)),packet(2,0x9100,3,jpeg))),"short writes");
        check(pipe.terminators==1,"outgoing zero-length terminator");
        pipe.in.add(response(0x2001,4));p.request(0x1003,null,0);
        pipe.in.add(response(0x2001,0));p.request(0x1001,null,0);
        p.close();p.close();
        check(pipe.closeCount==1,"idempotent close");
    }
    private static void directRead()throws Exception{
        Cable pipe=new Cable();
        UsbPtpPackets packets=new UsbPtpPackets(pipe,1024);
        byte[] jpeg=new byte[2*262144+16384-12+513];
        for(int i=0;i<jpeg.length;i++)jpeg[i]=(byte)(i*31+i/997);
        byte[] body=packet(2,0x1009,0,jpeg);
        int p=16384;
        pipe.in.add(Arrays.copyOf(body,p));
        for(int n:new int[]{262144,0,260096,2048}){
            pipe.in.add(Arrays.copyOfRange(body,p,p+n));p+=n;
        }
        pipe.in.add(join(Arrays.copyOfRange(body,p,body.length),response(0x2001,0)));
        PtpWire.Result result=packets.request(0x1009,null,jpeg.length,0xffffc001);
        check(result.code==0x2001&&Arrays.equals(jpeg,result.data),"large direct read, short packet and joined response");
        packets.close();
    }
    // A failed bulk IN can leave the next bytes available, or it can lose bytes.
    // A second GetObject could consume the next shot in the camera's queue.
    private static final class InterruptedRead extends Cable {
        final byte[] bytes;
        int cursor,failAt,failures=1,lost,errors,attempts,largestAfterError;
        boolean attached=true;
        final ArrayDeque<String> log=new ArrayDeque<>();
        InterruptedRead(byte[] source,int at){bytes=source;failAt=at;}
        @Override public boolean canRetryRead(){return attached;}
        @Override public void diagnostic(String message){log.add(message);}
        @Override public int transfer(boolean input,byte[] dst,int pos,int count,int timeout)throws IOException{
            if(!input)return super.transfer(false,dst,pos,count,timeout);
            check(timeout>0&&timeout<=4000,"unbounded IN timeout");
            attempts++;
            if(errors>0)largestAfterError=Math.max(largestAfterError,count);
            if(cursor>=failAt&&errors<failures){errors++;cursor+=lost;return -1;}
            if(cursor>=bytes.length)return super.transfer(true,dst,pos,count,timeout);
            int n=Math.min(bytes.length-cursor,count);
            if(cursor<failAt)n=Math.min(n,failAt-cursor);
            System.arraycopy(bytes,cursor,dst,pos,n);cursor+=n;return n;
        }
    }
    private static void interruptedCapture()throws Exception{
        byte[] jpeg=new byte[2*1024*1024+37];
        for(int i=0;i<jpeg.length;i++)jpeg[i]=(byte)(i*17+i/811);
        jpeg[0]=-1;jpeg[1]=-40;jpeg[jpeg.length-2]=-1;jpeg[jpeg.length-1]=-39;
        byte[] data=packet(2,0x1009,0,jpeg),stream=join(data,response(0x2001,0));
        int handle=0xffffc001;
        for(int at:new int[]{0,16384,16384+262144,data.length-127,data.length,data.length+5}){
            InterruptedRead pipe=new InterruptedRead(stream,at);
            UsbPtpPackets p=new UsbPtpPackets(pipe,1024);
            PtpWire.Result result=p.request(0x1009,null,jpeg.length,handle);
            check(result.code==0x2001&&Arrays.equals(result.data,jpeg),"JPEG changed after IN failure at "+at);
            check(pipe.errors==1&&pipe.largestAfterError<=16384,"missing small-read fallback");
            check(pipe.log.size()==1&&pipe.log.peek().contains("返回 -1"),"missing transfer diagnostics");
            check(Arrays.equals(pipe.expect(),packet(1,0x1009,0,words(handle))),"replayed capture");
            check(pipe.closeCount==0,"closed on transient read");
            byte[] frame={-1,-40,-1,42,-1,-39};
            pipe.in.add(join(packet(2,0x1009,1,frame),response(0x2001,1)));
            PtpWire.Result next=p.request(0x1009,null,1024,0xffffc002);
            check(next.code==0x2001&&Arrays.equals(frame,next.data),"next live frame lost sync");
            check(Arrays.equals(pipe.expect(),packet(1,0x1009,1,words(0xffffc002))),"incorrect next transaction");
            p.close();
        }
        System.out.println("PASS: one failed USB IN during JPEG, exact bytes, no command replay, next preview");
    }
    private static void failedIn(InterruptedRead pipe,int op,int handle)throws Exception{
        UsbPtpPackets p=new UsbPtpPackets(pipe,1024);
        try{p.request(op,null,65536,handle);throw new AssertionError("damaged transaction returned data");}
        catch(IOException expected){check(expected.getMessage().contains(Integer.toHexString(op)),"no opcode");}
        check(pipe.closeCount==1,"failed capture must close the session");
        check(Arrays.equals(pipe.expect(),packet(1,op,0,words(handle))),"failed command replayed");
    }
    private static void interruptedFailures()throws Exception{
        byte[] body=packet(2,0x1009,0,new byte[32768]);
        byte[] bytes=join(body,response(0x2001,0));
        InterruptedRead twice=new InterruptedRead(bytes,0);twice.failures=2;
        failedIn(twice,0x1009,0xffffc001);
        check(twice.attempts==2,"unbounded retries");
        InterruptedRead detach=new InterruptedRead(bytes,0);detach.attached=false;
        failedIn(detach,0x1009,0xffffc001);
        check(detach.attempts==1,"read after detach or cancellation");
        for(int lost:new int[]{1,12,1024}){
            InterruptedRead partial=new InterruptedRead(bytes,16384);partial.lost=lost;
            failedIn(partial,0x1009,0xffffc001);
        }
        failedIn(new InterruptedRead(join(body,response(0x2001,1)),16384),0x1009,0xffffc001);
        InterruptedRead live=new InterruptedRead(bytes,0);
        failedIn(live,0x1009,0xffffc002);
        check(live.attempts==1,"retried live view");
        InterruptedRead info=new InterruptedRead(bytes,0);
        failedIn(info,0x1008,0xffffc001);
        check(info.attempts==1,"retried object info");
        System.out.println("PASS: repeated IN errors, detach, missing bytes, wrong response ID and retry scope");
    }
    private static void reject(byte[]...input)throws Exception{
        Cable pipe=new Cable();pipe.in.addAll(Arrays.asList(input));
        UsbPtpPackets p=new UsbPtpPackets(pipe,512);
        try{p.request(0x1009,null,4);throw new AssertionError("bad transfer accepted");}
        catch(IOException expected){}
        check(pipe.closeCount==1,"failed transfer must release the interface");
        try{p.request(0x1009,null,4);throw new AssertionError("desynchronized session reused");}
        catch(IOException expected){}
        check(pipe.expect().length==12,"command replayed");
    }
    private static void stopWhileReading()throws Exception{
        CountDownLatch started=new CountDownLatch(1),finish=new CountDownLatch(1);
        Cable pipe=new Cable(){
            @Override public int transfer(boolean input,byte[] data,int pos,int length,int timeout)throws IOException{
                if(input){
                    started.countDown();
                    try{check(finish.await(2,TimeUnit.SECONDS),"close blocked the UI");}
                    catch(InterruptedException e){throw new IOException(e);}
                }
                return super.transfer(input,data,pos,length,timeout);
            }
        };
        pipe.in.add(response(0x2001,0));
        UsbPtpPackets packets=new UsbPtpPackets(pipe,512);
        FutureTask<Boolean> worker=new FutureTask<>(()->{
            try{packets.request(0x1001,null,4);return false;}
            catch(IOException stopped){return true;}
        });
        new Thread(worker).start();
        check(started.await(2,TimeUnit.SECONDS),"no read started");
        packets.close();packets.close();
        check(pipe.closeCount==0,"interface freed while a native transfer is still using it");
        finish.countDown();
        check(worker.get(2,TimeUnit.SECONDS)&&pipe.closeCount==1,"stop was ignored");
    }
    public static void main(String[] args)throws Exception{
        session();
        directRead();
        interruptedCapture();
        interruptedFailures();
        byte[] valid=packet(2,0x1009,0,words(123));
        reject(words(-1,0x10090002,0)); // unbounded transfer
        reject(words(11,0x10090002,0));
        reject(packet(2,0x1009,0,new byte[5]));
        reject(response(0x2001,1));
        reject(packet(2,0x1008,0,new byte[0]));
        reject(valid,valid);
        reject(packet(3,0x2001,0,new byte[1]));
        reject(Arrays.copyOf(valid,14));
        reject(new byte[0],new byte[0],new byte[0],new byte[0]);
        stopWhileReading();
        System.out.println("PASS: USB PTP split frames, short writes, session IDs, limits, disconnect and cancellation");
    }
}
