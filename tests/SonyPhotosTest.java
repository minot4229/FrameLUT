package studio.framelut;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** No camera, network, user files or Android runtime required. */
public final class SonyPhotosTest {
    private static final long T=1750000000123L;
    private static final int JPG=0x3801;
    private interface BadInput {void run() throws IOException;}
    private static void invalid(BadInput action)throws IOException{
        try{action.run();throw new AssertionError("Invalid data accepted");}
        catch(IOException expected){}
    }
    private static void check(boolean value,String message){
        if(!value)throw new AssertionError(message);
    }
    private static ByteBuffer buffer(){return ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);}
    private static byte[] bytes(ByteBuffer b){return Arrays.copyOf(b.array(),b.position());}

    private static void capabilities()throws IOException{
        ByteBuffer info=buffer();
        info.putShort((short)100).putInt(0x11).putShort((short)1).put((byte)0).putShort((short)0);
        int[] ops={0x9201,0x9202,0x923b,0x923c,0x923d,0x9251};
        info.putInt(ops.length);
        for(int opcode:ops)info.putShort((short)opcode);
        info.put(new byte[16]).put((byte)5).put("Sony\0".getBytes(StandardCharsets.UTF_16LE));
        Set<Integer> supported=SonyPhotos.operations(bytes(info));
        check(supported.contains(0x923b)&&supported.contains(0x923d)&&supported.contains(0x9251),"missing operations");
        invalid(()->SonyPhotos.operations(new byte[7]));
        check(!SonyPhotos.ready(new byte[0]),"empty negotiation");
        check(!SonyPhotos.ready(bytes(buffer().putShort((short)300).putInt(0).putInt(0))),"empty lists");
        byte[] ready=bytes(buffer().putShort((short)300).putInt(1).putShort((short)0xd215).putInt(0));
        check(SonyPhotos.ready(ready),"valid negotiation");
        invalid(()->SonyPhotos.ready(Arrays.copyOf(ready,ready.length-1)));
        check(SonyPhotos.checkDates(new byte[4])==0,"empty card");
        byte[] dates=bytes(buffer().putInt(2).putLong(T).putLong(T+200));
        check(SonyPhotos.checkDates(dates)==2,"date list");
        invalid(()->SonyPhotos.checkDates(Arrays.copyOf(dates,dates.length-1)));
        invalid(()->SonyPhotos.checkDates(bytes(buffer().putInt(Integer.MAX_VALUE))));
    }

    private static void destination(){
        ByteBuffer prop=buffer().putShort((short)0xd222).putShort((short)4)
                .put((byte)1).put((byte)1).putShort((short)0x11).putShort((short)0x10).put((byte)0);
        check(!SonyPhotos.savesToHost(0x2001,bytes(prop)),"card only, default is both");
        prop.putShort(6,(short)0x10).putShort(8,(short)0x01);
        check(SonyPhotos.savesToHost(0x2001,bytes(prop)),"host only");
        byte[] both=bytes(prop.putShort(8,(short)0x11));
        check(SonyPhotos.savesToHost(0x2001,both),"host and card");
        for(int n=0;n<both.length;n++)
            check(!SonyPhotos.savesToHost(0x2001,Arrays.copyOf(both,n)),"truncated destination");
        for(int code:new int[]{0x2005,0x2019,0x2002})
            check(!SonyPhotos.savesToHost(code,both),"unavailable destination");
        check(!SonyPhotos.savesToHost(0x2001,bytes(prop.putShort(8,(short)0x101))),"unknown destination");
        prop.putShort(8,(short)0x11).putShort(2,(short)6);
        check(!SonyPhotos.savesToHost(0x2001,bytes(prop)),"unknown property type");
        prop.putShort(2,(short)4).putShort(0,(short)0xd215);
        check(!SonyPhotos.savesToHost(0x2001,bytes(prop)),"different property");
    }

    private static void file(ByteBuffer b,int id,String path,int format,long length,boolean av){
        byte[] name=(path+"\0").getBytes(StandardCharsets.UTF_8);
        b.putInt(id).putInt(name.length).put(name).putInt(format).putLong(length).put(new byte[32]);
        b.putInt(1).putInt(7008).putInt(4672);
        if(av)b.putInt(1).put(new byte[76]).putInt(1).put(new byte[16]);
        else b.putInt(0).putInt(0);
    }
    private static byte[] record(int id,long created,int group,long size){
        ByteBuffer b=buffer();
        b.putInt(1).putInt(id).putInt(100).putInt(id).putInt(group==0?0:1).putInt(group).putInt(0);
        b.putLong(created).putLong(created).putLong(created+3600000L).putLong(created+3600000L);
        b.putInt(-1).putInt(0).putInt(0).putInt(3).put(new byte[]{5,6,7});
        b.putInt(size==0?1:2);
        file(b,1,"A:/DCIM/100MSDCF/PHOTO.ARW",0xb101,5L<<32,true);
        if(size!=0)file(b,0x8210,"A:/DCIM/100MSDCF/PHOTO"+id+".JPG",JPG,size,false);
        return bytes(b);
    }
    private static byte[] page(byte[]...items){
        ByteBuffer b=buffer();
        b.putInt(100).put(new byte[0x8c]).putInt(items.length);
        for(byte[] x:items)b.put(x);
        return bytes(b);
    }
    private static void parsing()throws IOException{
        byte[] mixed=page(record(1,T,0,75000),record(2,T+10,1,0),record(3,T+20,1,2L<<32));
        SonyPhotos.Page p=SonyPhotos.parsePage(mixed);
        check(p.count==3&&p.end==T+20,"page cursor");
        SonyPhotos.Shot s=p.entries.get(0);
        check(s.file==0x8210&&s.content==1&&s.name.equals("PHOTO1.JPG")&&s.bytes==75000,"JPEG selection");
        check(p.entries.get(1).name==null&&p.entries.get(2).bytes<0,"RAW and oversized skipped");
        for(int n=0;n<mixed.length;n++){
            final int len=n;
            invalid(()->SonyPhotos.parsePage(Arrays.copyOf(mixed,len)));
        }
        for(int index:new int[]{0x90,0x94+72,0x94+79,0x94+87}){
            byte[] corrupted=mixed.clone();
            ByteBuffer.wrap(corrupted).order(ByteOrder.LITTLE_ENDIAN).putInt(index,-1);
            invalid(()->SonyPhotos.parsePage(corrupted));
        }
        byte[] dummy=record(4,T+30,1,2000);
        dummy[68]=1;
        check(SonyPhotos.parsePage(page(dummy)).entries.isEmpty(),"dummy contents");
        check(SonyPhotos.parsePage(page()).count==0,"empty page");
    }
    private static void bursts()throws IOException{
        byte[] old=record(10,T,0,5000);
        byte[] a=record(11,T+20,42,5000),b=record(12,T+20,42,5000),c=record(13,T+60,43,5000);
        SonyPhotos.Selection last=new SonyPhotos.Selection(true);
        last.accept(SonyPhotos.parsePage(page(old)),true,0);
        check(last.take(900).isEmpty(),"baseline must not deliver old files");
        last.accept(SonyPhotos.parsePage(page(old,a)),false,1000);
        check(last.take(1100).isEmpty(),"wait for burst");
        SonyPhotos.Page latest=SonyPhotos.parsePage(page(old,b,a,c));
        last.accept(latest,false,1200);
        List<SonyPhotos.Shot> first=last.take(1300);
        check(first.size()==1&&first.get(0).content==12,"group and equal-time tie break");
        last.accept(latest,false,1900);
        check(last.take(1999).isEmpty(),"quiet period");
        check(last.take(2000).get(0).content==13,"last group trailing edge");
        last.accept(latest,false,2600);
        check(last.take(4200).isEmpty(),"repeating page");
        SonyPhotos.Selection all=new SonyPhotos.Selection(false);
        all.accept(SonyPhotos.parsePage(page(old)),true,0);
        all.accept(latest,false,1000);
        List<SonyPhotos.Shot> ordered=all.take(1000);
        check(ordered.size()==3&&ordered.get(0).content==11&&ordered.get(2).content==13,"all in order");
        SonyPhotos.Selection fallback=new SonyPhotos.Selection(true);
        fallback.accept(SonyPhotos.parsePage(page(
            record(21,T,0,2300),record(22,T+50,0,3000),record(23,T+950,0,4000))),false,100);
        List<SonyPhotos.Shot> separated=fallback.take(1000);
        check(separated.size()==2&&separated.get(0).content==22&&separated.get(1).content==23,"ungrouped time gap");
    }
    private static void lateJpeg()throws IOException{
        SonyPhotos.Selection selection=new SonyPhotos.Selection(false);
        selection.accept(SonyPhotos.parsePage(page(record(30,T,0,0))),true,0);
        selection.accept(SonyPhotos.parsePage(page(record(30,T,0,5000),record(31,T,0,0))),false,1000);
        check(selection.take(1000).isEmpty()&&selection.missing,"ignore baseline and wait for JPEG");
        SonyPhotos.Page ready=SonyPhotos.parsePage(page(record(30,T,0,5000),record(31,T,0,5000)));
        selection.accept(ready,false,2000);
        List<SonyPhotos.Shot> shots=selection.take(2000);
        check(shots.size()==1&&shots.get(0).content==31,"new JPEG on existing RAW entry");
        selection.accept(ready,false,3000);
        check(selection.take(3000).isEmpty(),"late JPEG delivered only once");
    }
    private static void chunks()throws IOException{
        int block=4*1024*1024;
        SonyPhotos.Shot s=SonyPhotos.parsePage(page(record(7,T,0,block+2))).entries.get(0);
        check(Arrays.equals(SonyPhotos.chunkParams(s,2,0),new int[]{7,0x02008210,0,0,block}),"slot and file packing");
        check(Arrays.equals(SonyPhotos.chunkParams(s,1,block),new int[]{7,0x01008210,block,0,0x80000002}),"final chunk");
        invalid(()->SonyPhotos.chunkParams(s,0,0));
        invalid(()->SonyPhotos.chunkParams(s,1,s.bytes));
        SonyPhotos.Shot atLimit=SonyPhotos.parsePage(page(record(8,T,0,64L<<20))).entries.get(0);
        check(SonyPhotos.chunkParams(atLimit,1,0)[4]==block,"64 MiB inclusive");
        SonyPhotos.Shot big=SonyPhotos.parsePage(page(record(8,T,0,(64L<<20)+1))).entries.get(0);
        invalid(()->SonyPhotos.chunkParams(big,1,0));
        SonyPhotos.verifyJpeg(new byte[]{-1,-40,10,12,-1,-39});
        invalid(()->SonyPhotos.verifyJpeg(new byte[]{-1,-40,10,12,-1}));
        invalid(()->SonyPhotos.verifyJpeg(new byte[0]));
    }
    private static void wiredSession()throws Exception{
        // The still and the preview use different object handles and must never share the sink.
        class Session implements SonyPhotos.Sink,SonyLive.Sink,PtpTransport {
            int polls,previews,reads;
            boolean done,closed,sessionClosed;
            final long deadline=System.nanoTime()+8000000000L;
            final byte[] still={-1,-40,-1,1,2,3,-1,-39};
            public void status(String s){}
            public boolean stopped(){return done||System.nanoTime()>deadline;}
            public boolean accepting(){return true;}
            public void frame(byte[] d,int off,int n){check(n==6&&d[3]==99,"preview mix-up");previews++;}
            public void noFrame(String error){throw new AssertionError(error);}
            public void received(String name,byte[] data){
                check(name.endsWith("PHOTO3.JPG")&&Arrays.equals(still,data),"did not deliver final JPEG");
                done=true;
            }
            public void close(){closed=true;}
            public long eventCounter(){return 0;}
            public PtpWire.Result request(int op,byte[] tx,int max,int...args){
                check(tx==null&&!closed,"unexpected upload or closed session");
                byte[] value=new byte[0];
                switch(op){
                    case 0x1001:
                        ByteBuffer b=buffer().putShort((short)100).putInt(0x11).putShort((short)1)
                            .put((byte)0).putShort((short)0).putInt(5);
                        for(int code:new int[]{0x9201,0x9202,0x923b,0x923c,0x923d})b.putShort((short)code);
                        value=bytes(b.put(new byte[17]));break;
                    case 0x1002:case 0x9201:case 0x1008:break;
                    case 0x9202:value=bytes(buffer().putShort((short)300).putInt(1).putShort((short)0xd215).putInt(0));break;
                    case 0x1009:value=new byte[]{-1,-40,-1,99,-1,-39};break;
                    case 0x923b:value=bytes(buffer().putInt(1).putLong(T));break;
                    case 0x923c:
                        value=polls++==0?page(record(1,T,0,8)):
                            page(record(1,T,0,8),record(2,T+5000,5,8),record(3,T+5100,5,8));break;
                    case 0x923d:check(args[0]==3,"read an old photo");value=still;reads++;break;
                    case 0x1003:sessionClosed=true;break;
                    default:throw new AssertionError(op);
                }
                check(value.length<=max,"wire limit");
                return new PtpWire.Result(0x2001,new int[0],value);
            }
        }
        Session s=new Session();
        new SonyPhotos(s,s,new SonyLive(s,s)).watch(1,true);
        check(s.done&&s.previews>1&&s.reads==1&&s.closed&&s.sessionClosed,"interleaving or close");
        System.out.println("PASS: one Sony USB session, preview + final burst JPEG + session close");
    }
    public static void main(String[] args)throws Exception{
        wiredSession();
        capabilities();destination();parsing();bursts();lateJpeg();chunks();
        System.out.println("PASS: Sony Remote destination, metadata, bounds, baseline, bursts, late JPEG and chunks");
    }
}
