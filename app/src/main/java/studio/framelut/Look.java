package studio.framelut;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Locale;

/** Immutable sRGB 3D lookup table. The .cube order is red fastest. */
public final class Look {
    public final String id, name;
    private final int[] table;
    private final int[][] index,weight;
    final File source;
    final long added;
    private final int n;
    private static final float[] ZERO = {0,0,0}, ONE = {1,1,1};
    public static final Look ORIGINAL = new Look("plain","原图",0,null,ZERO,ONE);

    // Catalogue entries carry no cube or interpolation arrays. Resolve on a worker first.
    Look(File file){
        source=file;added=file.lastModified();id=file.getName();name=id.substring(0,id.length()-5);
        n=0;table=null;index=null;weight=null;
    }
    private Look(String id,String name,int size,int[] values,float[] min,float[] max){
        source=null;added=0;
        index=new int[3][256];weight=new int[3][256];
        this.id=id; this.name=name; table=values; n=size;
        if(n==0)return;
        for(int c=0;c<3;c++){
            if(!(min[c]<max[c]) || !Float.isFinite(max[c]-min[c]))throw new IllegalArgumentException("无效的 LUT 输入范围");
            for(int i=0;i<256;i++){
                float x=Math.min(1f,Math.max(0f,(i/255f-min[c])/(max[c]-min[c])))*(n-1);
                int lo=Math.min(n-2,(int)x);
                index[c][i]=lo*(c==0?1:c==1?n:n*n);
                weight[c][i]=Math.round((x-lo)*256f);
            }
        }
    }
    private static int pack(double r,double g,double b) {
        return 0xff000000 | (channel(r)<<16) | (channel(g)<<8) | channel(b);
    }
    private static int channel(double x) {return (int)(Math.min(1,Math.max(0,x))*255+.5);}
    private static float[] triple(String[] a,int pos){
        if(a.length!=pos+3)throw new IllegalArgumentException("数据必须有三列");
        float[] t=new float[3];
        for(int i=0;i<3;i++){
            t[i]=Float.parseFloat(a[i+pos]);
            if(!Float.isFinite(t[i]))throw new IllegalArgumentException("色表包含无效数值");
        }
        return t;
    }
    public static Look read(String id,String name,InputStream stream)throws IOException{
        int size=0, count=0;
        int[] table=null;
        float[] min=ZERO,max=ONE;
        int total=0;
        try(BufferedReader r=new BufferedReader(new InputStreamReader(stream,"UTF-8"))){
            String line;
            while((line=r.readLine())!=null){
                total+=line.length()+1;
                if(line.length()>4096 || total>24*1024*1024)throw new IOException("LUT 文件过大");
                int mark=line.indexOf('#');
                if(mark>=0)line=line.substring(0,mark);
                line=line.replace("\uFEFF","").trim();
                if(line.isEmpty())continue;
                String[] a=line.split("\\s+");
                switch(a[0].toUpperCase(Locale.ROOT)){
                    case "TITLE": break;
                    case "DOMAIN_MIN": min=triple(a,1); break;
                    case "DOMAIN_MAX": max=triple(a,1); break;
                    case "LUT_3D_INPUT_RANGE":
                        if(a.length!=3) throw new IOException("输入范围无效");
                        min=triple(new String[]{a[1],a[1],a[1]},0);
                        max=triple(new String[]{a[2],a[2],a[2]},0);
                        break;
                    case "LUT_1D_SIZE": throw new IOException("请使用 3D .cube 色表");
                    case "LUT_3D_SIZE":
                        if(table!=null || a.length!=2)throw new IOException("色表尺寸无效");
                        size=Integer.parseInt(a[1]);
                        if(size<2 || size>65)throw new IOException("支持 2 至 65 阶 3D LUT");
                        table=new int[size*size*size];
                        break;
                    default:
                        if(table==null || count>=table.length)throw new IOException("色表行数或格式有误");
                        float[] t=triple(a,0);
                        table[count++]=pack(t[0],t[1],t[2]);
                }
            }
            if(table==null || count!=table.length)throw new IOException("LUT 数据不完整");
            return new Look(id,name,size,table,min,max);
        } catch(IllegalArgumentException e){throw new IOException("无效的 .cube 色表",e);}
    }
    public static Look preset(int style) {
        String[] names={"杏色胶片","青橙","冷调蓝","银盐"};
        final int s=17;
        int[] a=new int[s*s*s];
        for(int i=0;i<a.length;i++){
            double r=(i%s)/16.,g=(i/s%s)/16.,b=(i/s/s)/16.;
            double y=.25*r+.65*g+.10*b;
            switch(style){
                case 0: a[i]=pack(.065+.90*r+.09*y,.04+.91*g+.04*y,.052+.83*b+.018*y); break;
                case 1: a[i]=pack(1.11*r+.10*y-.092,1.01*g+.04-.054*y,.98*b+.107-.16*y); break;
                case 2: a[i]=pack(.84*r+.065*y+.018,.94*g+.025+.036*y,.92*b+.09+.024*y); break;
                default: double v=(.35*r+.53*g+.12*b)*1.14-.064;
                         a[i]=pack(v+.01,v+.005,v);
            }
        }
        return new Look("p"+style,names[style],s,a,ZERO,ONE);
    }
    private static int mix(int a,int b,int t){
        int inv=256-t;
        int rb=(((a&0xff00ff)*inv+(b&0xff00ff)*t+0x800080)>>>8)&0xff00ff;
        int g=(((a&0xff00)*inv+(b&0xff00)*t+0x8000)>>>8)&0xff00;
        return 0xff000000|rb|g;
    }

    // Independent upload buffers for the monitor, created only when its LUT changes.
    // OpenGL's x/y/z order already matches the cube's red/green/blue axes.
    int cubeSize(){return n;}
    ByteBuffer cubeRgba(){
        ByteBuffer data=ByteBuffer.allocateDirect(4*n*n*n);
        if(n>0)for(int p:table)
            data.put((byte)(p>>>16)).put((byte)(p>>>8)).put((byte)p).put((byte)255);
        data.flip();
        return data;
    }
    // The input domains and 1/256 interpolation weights are already encoded
    // in the CPU tables. Export normalized texel centers for GL_LINEAR.
    FloatBuffer cubeCoordinates(){
        FloatBuffer data=ByteBuffer.allocateDirect(n==0?0:256*4*4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        if(n>0)for(int i=0;i<256;i++){
            for(int c=0,stride=1;c<3;c++,stride*=n)
                data.put((index[c][i]/stride+weight[c][i]/256f+0.5f)/n);
            data.put(1f);
        }
        data.flip();
        return data;
    }

    public void apply(int[] pixels,int length){
        if(n==0)return;
        final int zOffset=n*n;
        for(int k=0;k<length;k++){
            int p=pixels[k],r=p>>16&255,g=p>>8&255,b=p&255;
            int i=index[0][r]+index[1][g]+index[2][b], j=i+zOffset;
            int x=weight[0][r],y=weight[1][g],z=weight[2][b];
            int c0=mix(mix(table[i],table[i+1],x),mix(table[i+n],table[i+n+1],x),y);
            int c1=mix(mix(table[j],table[j+1],x),mix(table[j+n],table[j+n+1],x),y);
            pixels[k]=mix(c0,c1,z);
        }
    }
}
