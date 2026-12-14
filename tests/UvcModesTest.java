package studio.framelut;

import java.util.Arrays;

public class UvcModesTest {
    static void check(boolean condition){if(!condition)throw new AssertionError();}
    static byte[] formats(String...codes){
        byte[] descriptors=new byte[9+27*codes.length];
        descriptors[0]=9;descriptors[1]=4;descriptors[5]=14;descriptors[6]=2;
        int p=9;
        for(String code:codes){
            descriptors[p]=27;descriptors[p+1]=0x24;descriptors[p+2]=4;
            for(int i=0;i<4;i++)descriptors[p+5+i]=(byte)code.charAt(i);
            descriptors[p+21]=16;
            p+=27;
        }
        return descriptors;
    }
    public static void main(String[] args){
        byte[] yuy2=formats("YUY2");
        check(UvcModes.yuy2(yuy2));
        check(!UvcModes.yuy2(formats("NV12")));
        check(!UvcModes.yuy2(formats("I420","YUY2")));
        check(!UvcModes.yuy2(formats("YUY2","NV12")));
        check(!UvcModes.yuy2(null));
        check(!UvcModes.yuy2(new byte[]{0,4}));
        for(int i=0;i<yuy2.length;i++)check(!UvcModes.yuy2(Arrays.copyOf(yuy2,i)));
        yuy2[6]=1;check(!UvcModes.yuy2(yuy2));
        yuy2[6]=2;yuy2[30]=12;check(!UvcModes.yuy2(yuy2));
        check(UvcModes.score(720,720,30,true)<UvcModes.score(720,1080,30,true));
        check(UvcModes.score(1080,1080,30,true)<UvcModes.score(1080,720,30,true));
        check(UvcModes.score(1080,1080,25,true)<UvcModes.score(1080,1080,30,false));
        check(UvcModes.fallback(1080,30,720,25));
        check(UvcModes.fallback(720,60,720,30));
        check(!UvcModes.fallback(720,30,720,30));
        check(!UvcModes.fallback(720,30,1080,25));
        check(!UvcModes.fallback(1080,60,720,60));
        System.out.println("PASS: UVC descriptors, YUV420 guard, MJPEG preference and bounded fallback");
    }
}
