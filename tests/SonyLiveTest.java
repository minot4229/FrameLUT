package studio.framelut;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

public class SonyLiveTest {
    static void check(boolean condition){if(!condition)throw new AssertionError();}
    private static void focus(){
        ByteBuffer b=ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(16).putInt(16).putInt(32).putInt(184);
        b.put(new byte[]{-1,-40,-1,2,-1,-39});
        b.putShort(32,(short)0x68);
        b.position(32+40+16);
        for(int i=1;i<=3;i++){
            b.putInt(640*1024).putInt(480*1024).putShort((short)1);
            b.position(b.position()+6);
            b.putShort((short)i).putShort((short)(i==1?2:1)).putInt(0);
            b.putInt(320*1024).putInt(240*1024).putInt(120*1024).putInt(320*1024);
        }
        b.putShort((short)0xd9ff);
        byte[] data=b.array();
        check(SonyLive.length(data,16)==6);
        SonyFocus info=SonyFocus.parse(data,16,6);
        check(info.count==3&&info.locked==1&&info.version==0x68);
        SonyFocus.Box f=info.boxes[0];
        check(f.left==.25f&&f.right==.75f&&f.top==.375f&&f.bottom==.625f);
        check(info.boxes[1].group==2&&info.boxes[2].group==3);
        for(int n=0;n<216;n++)check(SonyFocus.parse(Arrays.copyOf(data,n),16,6).count==0);
        b.putInt(88,0);check(SonyFocus.parse(data,16,6).count==2);
        b.putShort(96,(short)0xffff);check(SonyFocus.parse(data,16,6).count==0);
        b.putInt(8,16);check(SonyFocus.parse(data,16,6).count==0);
        b.putInt(8,Integer.MAX_VALUE);check(SonyFocus.parse(data,16,6).count==0);
        System.out.println("PASS: AF, face and tracking rectangles, locked state, metadata isolation and invalid blocks");
    }
    private static void info()throws Exception{
        ByteBuffer b=ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        b.putLong(9);
        b.putShort((short)0x5007).putShort((short)4).putShort((short)0).putShort((short)0).putShort((short)280).put((byte)0);
        b.putShort((short)0xd20d).putShort((short)6).putShort((short)0).putInt(0).putInt(0x1007d).put((byte)0);
        b.putShort((short)0xd21e).putShort((short)6).putShort((short)0).putInt(0).putInt(640).put((byte)0);
        b.putShort((short)0x5010).putShort((short)3).putShort((short)0).putShort((short)0).putShort((short)-300).put((byte)1);
        b.putShort((short)-5000).putShort((short)5000).putShort((short)100);
        b.putShort((short)0xd278).putShort((short)0xffff).putShort((short)0).put((byte)0).put((byte)3);
        b.putShort((short)'A').putShort((short)'B').putShort((short)0).put((byte)0);
        b.putShort((short)0x4400).putShort((short)0x4004).putShort((short)0).putInt(0).putInt(1).putShort((short)2).put((byte)0);
        b.putShort((short)0x5013).putShort((short)6).putShort((short)0).putInt(1);
        int drive=b.position();
        b.putInt(0x10002).put((byte)0);
        b.putShort((short)0xd0fa).putShort((short)4).putShort((short)0).putShort((short)1);
        int look=b.position();
        b.putShort((short)6).put((byte)0);
        b.putShort((short)0xd1de).putShort((short)2).putShort((short)0).put((byte)0);
        int flag=b.position();
        b.put((byte)1).put((byte)2).putShort((short)2).putShort((short)256).putShort((short)0);
        byte[] data=Arrays.copyOf(b.array(),b.position());
        SonyInfo info=SonyInfo.parse(data);
        check(info.size()==8&&info.gridOn()==1&&info.gridKind()==0);
        check(info.side().equals("连拍 Hi+\n风格 FL")&&!info.bar().contains("连拍"));
        ByteBuffer update=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        update.putInt(drive,1).putShort(look,(short)0x103);
        check(SonyInfo.parse(data).side().equals("单拍\n风格 自定 3"));
        update.putInt(drive,0x10007).putShort(look,(short)0x777);
        check(SonyInfo.parse(data).side().equals("连拍 Mid")&&SonyInfo.parse(data).details(false).contains("0x777"));
        check(info.bar().equals("1/125\nF2.8\nISO 640\n-0.3 EV"));
        check(!info.details(true).contains("D278")&&info.details(true).contains("4400"));
        check(info.guides(0,true)==1&&info.guides(2,true)==2&&info.guides(0,false)==0);
        data[flag]=0;
        check(SonyInfo.parse(data).guides(2,true)==0&&SonyInfo.parse(data).guides(3,false)==3);
        for(int n=0;n<data.length;n++){
            try{SonyInfo.parse(Arrays.copyOf(data,n));throw new AssertionError("truncated properties");}
            catch(IOException expected){}
        }
        System.out.println("PASS: Sony exposure, drive changes, creative looks, privacy filtering, body grid and manual overrides");
    }
    public static void main(String[] args)throws Exception{
        info();
        focus();
        byte[] b={9,0,0,0,-1,-40,-1,0,1,-1,-40,-1,22,-1,-39,0};
        check(SonyLive.start(b)==9&&SonyLive.length(b,9)==6);
        check(SonyLive.start(new byte[]{-1,-40,-1,-1,-39})==0);
        check(SonyLive.start(new byte[]{-1,-1,-1,127,0})<0);
        check(SonyLive.start(new byte[2])<0);
        check(SonyLive.length(new byte[]{-1,-40,-1,0,0},0)==0);
        check(SonyLive.length(b,-1)==0);
        int[] count={0,0};
        PtpTransport wire=new PtpTransport(){
            public PtpWire.Result request(int op,byte[] tx,int n,int...p)throws IOException{
                check(tx==null&&p.length==1&&p[0]==0xffffc002);
                check(op==(count[0]++==0?0x1008:0x1009));
                return new PtpWire.Result(0x2001,new int[0],b);
            }
            public void close(){}
            public long eventCounter(){return 0;}
        };
        SonyLive live=new SonyLive(wire,new SonyLive.Sink(){
            public boolean accepting(){return true;}
            public void frame(byte[] data,int off,int len){check(off==9&&len==6);count[1]++;}
            public void noFrame(String s){throw new AssertionError(s);}
        });
        live.tick();check(count[0]==2&&count[1]==1);
        System.out.println("PASS: Sony USB read-only preview, frame offsets, size and truncation");
    }
}
