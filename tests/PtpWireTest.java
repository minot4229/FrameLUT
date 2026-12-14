package studio.framelut;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.*;

/** Synthetic responder on localhost. No camera, Android, Internet or credentials required. */
public final class PtpWireTest {
    private static final byte[] GUID={1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16};
    private static final int CONNECTION=0x92abcdef;
    private static void require(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    private static ByteBuffer le(int n){return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);}
    private static void packet(Socket s,int type,ByteBuffer body)throws IOException{
        byte[] bytes=le(8+body.position()).putInt(8+body.position()).putInt(type)
            .put(body.array(),0,body.position()).array();
        // Break both the header and the payload across writes.
        s.getOutputStream().write(bytes,0,3);
        s.getOutputStream().write(bytes,3,bytes.length-3);
    }
    private static ByteBuffer read(Socket s,int expected)throws IOException{
        DataInputStream in=new DataInputStream(s.getInputStream());
        int n=Integer.reverseBytes(in.readInt())-8;
        require(n>=0&&n<=1024*1024,"size");
        require(Integer.reverseBytes(in.readInt())==expected,"expected packet "+expected);
        ByteBuffer b=le(n);
        in.readFully(b.array());
        return b;
    }
    private static Socket accept(ServerSocket server)throws IOException{
        Socket s=server.accept();
        s.setSoTimeout(5000);s.setTcpNoDelay(true);return s;
    }
    private static void op(Socket s,int opcode,int tx,boolean output,int...params)throws IOException{
        ByteBuffer b=read(s,6);
        require(b.getInt()==(output?2:1),"phase");
        require((b.getShort()&65535)==opcode&&b.getInt()==tx,"opcode or transaction id");
        for(int p:params)require(p==b.getInt(),"parameter");
        require(!b.hasRemaining(),"extra parameters");
    }
    private static void response(Socket s,int tx,int code,int...args)throws IOException{
        ByteBuffer b=le(26).putShort((short)code).putInt(tx);
        for(int arg:args)b.putInt(arg);
        packet(s,7,b);
    }
    private static void hello(Socket s)throws IOException{
        ByteBuffer b=read(s,1);
        byte[] guid=new byte[16];
        b.get(guid);
        require(Arrays.equals(guid,GUID),"GUID");
        byte[] name=new byte[b.remaining()-4];b.get(name);
        require(new String(name,StandardCharsets.UTF_16LE).equals("FrameLUT\0"),"friendly name");
        require(b.getInt()==0x10000,"protocol version");
    }
    interface Scenario {void run(Socket cmd,Socket events)throws Exception;}
    interface Client {void run(PtpWire wire)throws Exception;}
    private static void run(Scenario server,Client client)throws Exception{
        InetAddress loopback=InetAddress.getByName("127.0.0.1");
        try(ServerSocket listener=new ServerSocket(0,2,loopback)){
            listener.setSoTimeout(5000);
            FutureTask<Void> worker=new FutureTask<>(()->{
                try(Socket c=accept(listener)){
                    hello(c);
                    packet(c,2,le(64).putInt(CONNECTION).put(new byte[16])
                            .put("Test\0".getBytes(StandardCharsets.UTF_16LE)).putInt(0x10000));
                    try(Socket e=accept(listener)){
                        require(read(e,3).getInt()==CONNECTION,"paired event connection");
                        packet(e,4,le(0));
                        server.run(c,e);
                    }
                }
                return null;
            });
            Thread t=new Thread(worker,"PTP-responder");
            t.setDaemon(true);t.start();
            PtpWire.Factory factory=()->{
                Socket s=new Socket(loopback,listener.getLocalPort());
                s.setTcpNoDelay(true);s.setSoTimeout(5000);
                return new PtpWire.Pipe(){
                    public InputStream input()throws IOException{return s.getInputStream();}
                    public OutputStream output()throws IOException{return s.getOutputStream();}
                    public void close()throws IOException{s.close();}
                };
            };
            try(PtpWire wire=new PtpWire(factory,GUID)){client.run(wire);}
            finally{worker.get(7,TimeUnit.SECONDS);}
        }
    }
    private static void fullSession()throws Exception{
        byte[] upload=new byte[65539];
        for(int i=0;i<upload.length;i++)upload[i]=(byte)i;
        run((c,e)->{
            for(int code:new int[]{0xc203,0x4006,0x4002,0xc201,0xc206,0xc20d})
                packet(e,8,le(10).putShort((short)code).putInt(-1).putInt(99));
            packet(e,13,le(0));read(e,14);
            op(c,0x1001,0,false);
            packet(c,13,le(0));read(c,14);
            packet(c,9,le(12).putInt(0).putLong(5));
            packet(c,10,le(7).putInt(0).put(new byte[]{91,92,93}));
            packet(c,12,le(6).putInt(0).put(new byte[]{94,95}));
            response(c,0,0x2001,7,8);
            op(c,0x1002,0,false,1);response(c,0,0x2001);
            op(c,0x1004,1,false);response(c,1,0x2013,0xfeed);
            op(c,0x1009,2,false,47);
            packet(c,9,le(12).putInt(2).putLong(-1L));
            packet(c,10,le(9).putInt(2).put(new byte[]{1,2,3,4,5}));
            packet(c,12,le(4).putInt(2));
            response(c,2,0x2001);
            op(c,0x9100,3,true,-1);
            ByteBuffer start=read(c,9);
            require(start.getInt()==3&&start.getLong()==upload.length,"upload start");
            int index=0;
            for(int type:new int[]{10,12}){
                ByteBuffer part=read(c,type);require(part.getInt()==3,"upload id");
                while(part.hasRemaining())require(part.get()==upload[index++],"upload mismatch");
            }
            require(index==upload.length,"upload length");
            response(c,3,0x2001);
            op(c,0x1003,4,false);response(c,4,0x2001);
        },wire->{
            PtpWire.Result r=wire.request(0x1001,null,5);
            require(r.code==0x2001&&Arrays.equals(r.data,new byte[]{91,92,93,94,95}),"download");
            require(Arrays.equals(r.params,new int[]{7,8}),"response parameters");
            require(wire.eventCounter()==4,"event filtering or ping handling");
            require(wire.request(0x1002,null,0,1).data.length==0,"no data");
            r=wire.request(0x1004,null,100);
            require(r.code==0x2013&&r.params[0]==0xfeed&&r.data.length==0,"camera response");
            r=wire.request(0x1009,null,5,47);
            require(Arrays.equals(r.data,new byte[]{1,2,3,4,5}),"unknown length");
            require(wire.request(0x9100,upload,0,-1).code==0x2001,"upload");
            require(wire.request(0x1003,null,0).code==0x2001,"close session");
        });
    }
    private static void reject(Scenario bad)throws Exception{
        run((c,e)->{op(c,0x1004,0,false);bad.run(c,e);},w->{
            try{w.request(0x1004,null,4);throw new AssertionError("invalid packet accepted");}
            catch(IOException expected){/* expected */}
        });
    }
    public static void main(String[] args)throws Exception{
        fullSession();
        reject((c,e)->packet(c,9,le(12).putInt(0).putLong(5)));
        reject((c,e)->response(c,7,0x2001));
        reject((c,e)->c.getOutputStream().write(le(8).putInt(-1).putInt(9).array()));
        reject((c,e)->{
            packet(c,9,le(12).putInt(0).putLong(4));
            packet(c,12,le(5).putInt(0).put((byte)55));
        });
        CountDownLatch started=new CountDownLatch(1);
        run((c,e)->{
            op(c,0x1004,0,false);
            started.countDown();
            require(c.getInputStream().read()==-1,"command socket remains open");
            require(e.getInputStream().read()==-1,"event socket remains open");
        },w->{
            FutureTask<Boolean> blocked=new FutureTask<>(()->{
                try{w.request(0x1004,null,256);return false;}
                catch(IOException expected){return true;}
            });
            Thread thread=new Thread(blocked);thread.setDaemon(true);thread.start();
            require(started.await(2,TimeUnit.SECONDS),"request not observed");
            w.close();
            require(blocked.get(2,TimeUnit.SECONDS),"blocked read survived close");
        });
        System.out.println("PASS: PTP/IP handshake, ping, events, upload, download, errors, limits, close");
    }
}
