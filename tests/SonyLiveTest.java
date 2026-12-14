package studio.framelut;

import java.io.IOException;

public class SonyLiveTest {
    static void check(boolean condition){if(!condition)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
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
