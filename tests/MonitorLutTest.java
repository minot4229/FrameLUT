package studio.framelut;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/** Software model of the monitor shader's two LUT texture reads. No GPU required. */
public final class MonitorLutTest {
    private static void check(boolean value,String message){
        if(!value)throw new AssertionError(message);
    }
    private static Look identity(String domain)throws Exception{
        StringBuilder text=new StringBuilder("LUT_3D_SIZE 2\n").append(domain);
        for(int i=0;i<8;i++)
            text.append(i&1).append(' ').append((i>>1)&1).append(' ').append((i>>2)&1).append('\n');
        return Look.read("synthetic","模拟",new ByteArrayInputStream(
                text.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private static void verify(Look look){
        int n=look.cubeSize();
        ByteBuffer texture=look.cubeRgba();
        FloatBuffer coords=look.cubeCoordinates();
        check(texture.isDirect()&&texture.remaining()==n*n*n*4,"RGBA texture size");
        check(coords.isDirect()&&coords.remaining()==256*4,"coordinate texture size");
        int[] original=new int[4096];
        Random random=new Random(8739);
        for(int i=0;i<original.length;i++){
            original[i]=i<256?0xff000000|i*0x010101:random.nextInt()|0xff000000;
        }
        int[] expected=original.clone();
        look.apply(expected,expected.length);
        int[] lower=new int[3];
        double[] fraction=new double[3];
        for(int i=0;i<original.length;i++){
            for(int c=0;c<3;c++){
                int code=(original[i]>>(16-8*c))&255;
                double position=coords.get(code*4+c)*n-0.5;
                check(position>=-0.00001&&position<=n-1+0.00001,"lookup outside cube");
                lower[c]=Math.max(0,Math.min(n-2,(int)position));
                fraction[c]=position-lower[c];
            }
            int base=lower[0]+n*(lower[1]+n*lower[2]);
            for(int c=0;c<3;c++){
                double result=0;
                for(int corner=0;corner<8;corner++){
                    int x=corner&1,y=(corner>>1)&1,z=(corner>>2)&1;
                    int index=base+x+y*n+z*n*n;
                    double weight=(x==0?1-fraction[0]:fraction[0])
                            *(y==0?1-fraction[1]:fraction[1])*(z==0?1-fraction[2]:fraction[2]);
                    result+=weight*(texture.get(4*index+c)&255);
                }
                int cpu=(expected[i]>>(16-8*c))&255;
                // The photo renderer rounds each interpolation stage. GL_LINEAR
                // rounds once, so fully interpolated results can differ slightly.
                check(Math.abs(Math.round(result)-cpu)<=2,"GPU model diverged from "+look.name);
            }
        }
    }
    public static void main(String[] args)throws Exception{
        check(Look.ORIGINAL.cubeSize()==0,"original bypass");
        Look identity=identity("");
        ByteBuffer rgba=identity.cubeRgba();
        for(int i=0;i<8;i++){
            for(int c=0;c<3;c++)
                check((rgba.get(4*i+c)&255)==(((i>>c)&1)*255),"channel and axis order");
            check((rgba.get(4*i+3)&255)==255,"opaque");
        }
        rgba.put(0,(byte)255);
        check(identity.cubeRgba().get(0)==0,"immutable source");
        verify(identity);
        verify(identity("DOMAIN_MIN -0.05 0.2 0.25\nDOMAIN_MAX 1.5 0.85 0.9\n"));
        verify(identity("LUT_3D_INPUT_RANGE 0.25 0.75\n"));
        for(int i=0;i<4;i++)verify(Look.preset(i));
        System.out.println("PASS: monitor RGB axes, custom domains and LUT sampling model");
    }
}
