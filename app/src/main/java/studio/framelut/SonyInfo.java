package studio.framelut;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Read-only Sony Remote property snapshot (0x9209, protocol 3).
 * Keep only values needed on the monitor, never the raw descriptor packet. */
final class SonyInfo {
    static final int ALL=0x9209,GRID=0xd1de,GRID_TYPE=0xe10f,DRIVE=0x5013,LOOK=0xd0fa;
    static final int THIRDS=1,DIAGONALS=2,SQUARE=4;
    private static final long NA=Long.MIN_VALUE;
    private static final Map<Integer,String> labels=new LinkedHashMap<>();
    static {
        String names="500E 拍摄模式|D20D 快门速度|5007 光圈|D21E ISO|D023 当前感光度|5010 曝光补偿|"+
            "500A 对焦模式|D22C 对焦区域|D213 合焦状态|500B 测光|5005 白平衡|D20F 色温|5013 驱动模式|"+
            "D162 电子快门 Hi+ 速度|D163 电子快门 Hi 速度|D164 电子快门 Mid 速度|D165 电子快门 Lo 速度|"+
            "D0FA 创意外观|D103 自定义外观|D0FB 对比度|D0FC 高光|D0FD 阴影|D0FE 褪色|"+
            "D0FF 饱和度|D100 锐度|D101 锐度范围|D102 清晰度|"+
            "D218 电池余量|D204 总电量|D20E 电池状态|D205 总电池状态|D03A 供电来源|D251 温度警告|"+
            "D07B 镜头型号|D211 画幅比例|D203 图像尺寸|D253 文件格式|D252 JPEG 质量|D288 RAW 压缩|"+
            "D222 保存目的地|D268 直传尺寸|D269 RAW+J 传输格式|D215 待传图像|"+
            "D248 卡槽 1 状态|D249 卡槽 1 剩余张数|D24A 卡槽 1 剩余时长|D256 卡槽 2 状态|D257 卡槽 2 剩余张数|D258 卡槽 2 剩余时长|"+
            "D28B 卡槽 1 文件格式|D28C 卡槽 2 文件格式|D28D 卡槽 1 画质|D28E 卡槽 2 画质|D28F 卡槽 1 图像尺寸|D290 卡槽 2 图像尺寸|"+
            "D1DE 网格线显示|E10F 网格线类型|D26A 取景画质|D221 实时取景|D231 设置效果预览|D207 机身画面叠加|"+
            "D201 动态范围优化|D21B 照片效果|D23F 图片配置文件|D15E 色彩空间|D21C 白平衡 A/B|D210 白平衡 G/M|"+
            "500C 闪光模式|D200 闪光补偿|D262 无线闪光灯|D263 减轻红眼|D010 快门类型|D013 快门设置|D237 曝光步级|"+
            "D15B 长曝光降噪|D15C 高 ISO 降噪|D0D9 机身防抖|D29A APS-C 切换|D25C 变焦比例|D25F 变焦设置|"+
            "D255 AF 追踪灵敏度|D09B 人脸眼部检测|D234 识别目标|D254 对焦放大|D29C 定时自拍|D24F 间隔拍摄|"+
            "D21D 录制状态|D241 视频格式|D242 录制设置|D286 录制帧率|D0DA 视频防抖|D150 USB 供电|D27F FTP 状态";
        for(String item:names.split("\\|"))labels.put(Integer.parseInt(item.substring(0,4),16),item.substring(5));
    }
    private static final class Entry {
        long value=NA;
        String text;
        int type,options;
    }
    private final TreeMap<Integer,Entry> entries=new TreeMap<>();
    final int announced;
    private SonyInfo(int n){announced=n;}
    int size(){return entries.size();}
    private static void check(boolean ok)throws IOException{if(!ok)throw new IOException("机身参数格式不完整");}
    private static int width(int type)throws IOException{
        check(type>=1&&type<=10);
        return 1<<((type-1)/2);
    }
    private static long value(ByteBuffer b,int type,int code,Entry out)throws IOException{
        if(type==0xffff||(type&0x4000)!=0){
            int n=type==0xffff?b.get()&255:b.getInt();
            int unit=type==0xffff?2:width(type&~0x4000);
            check(n>=0&&n<=b.remaining()/unit);
            if(out!=null){
                if(code==0xd07b&&type==0xffff&&n<=96){
                    out.text=new String(b.array(),b.position(),n*unit,StandardCharsets.UTF_16LE).trim();
                }else out.text=type==0xffff?"文本已隐藏":"数组 · "+n+" 项";
            }
            b.position(b.position()+unit*n);return NA;
        }
        int bytes=width(type);
        if(bytes==1)return type==1?b.get():b.get()&255;
        if(bytes==2)return type==3?b.getShort():b.getShort()&65535;
        if(bytes==4)return type==5?b.getInt():b.getInt()&0xffffffffL;
        if(bytes==8)return b.getLong();
        check(b.remaining()>=16);b.position(b.position()+16);return NA;
    }
    static SonyInfo parse(byte[] data)throws IOException{
        try{
            ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            long count=b.getLong();check(count>0&&count<=2048);
            SonyInfo result=new SonyInfo((int)count);
            for(int i=0;i<count;i++){
                int code=b.getShort()&65535,type=b.getShort()&65535;
                b.getShort(); // writable and enabled
                value(b,type,code,null);
                Entry item=new Entry();item.type=type;
                item.value=value(b,type,code,item);
                int form=b.get()&255;
                check(form<=2);
                if(form==1)for(int j=0;j<3;j++)value(b,type,code,null);
                if(form==2)for(int list=0;list<2;list++){
                    int n=b.getShort()&65535;
                    check(n<=b.remaining());
                    for(int j=0;j<n;j++){
                        long v=value(b,type,code,null);
                        if(v>=0&&v<30)item.options|=1<<(int)v;
                    }
                }
                // No network addresses, serial numbers or user text on screen or in logs.
                if(code==0xd07c||code==0xd278||code==0xd223||code==0xd1d0||code==0xd2bf)continue;
                result.entries.put(code,item);
            }
            return result;
        }catch(java.nio.BufferUnderflowException e){throw new IOException("机身参数被截断",e);}
    }
    long get(int code){Entry v=entries.get(code);return v==null?NA:v.value;}
    int gridOn(){
        Entry g=entries.get(GRID);
        if(g==null||g.value==NA)return -1;
        if(g.options==6)return g.value==2?1:g.value==1?0:-1;
        return g.value==0?0:g.value==1?1:-1;
    }
    int gridKind(){
        Entry t=entries.get(GRID_TYPE);
        if(t==null||t.value==NA)return 0;
        long kind=t.value+((t.options&1)!=0?1:0);
        return kind==1?THIRDS:kind==2?SQUARE:kind==3?SQUARE|DIAGONALS:0;
    }
    int guides(int manual,boolean follow){
        if(!follow||gridOn()<0)return manual;
        if(gridOn()==0)return 0;
        return gridKind()!=0?gridKind():manual!=0?manual:THIRDS;
    }
    String gridNote(){
        return gridOn()<0?"未读到机身网格开关，使用手机设置":
            "机身网格"+(gridOn()==1?"开启":"关闭")+(gridKind()!=0?" · 已读取线型":" · 未提供线型，使用手机所选线型，默认三分线");
    }
    private static String number(double n){return String.format(Locale.ROOT,"%.1f",n).replaceFirst("\\.0$","");}
    private static String select(long v,String...names){return v>=1&&v<=names.length?names[(int)v-1]:null;}
    private static String drive(long v){
        if(v==1)return "单拍";
        if(v<0x10001||v>0x10009)return null;
        return select(v-0x10000,"连拍 Hi","连拍 Hi+","连拍 Hi 取景","连拍 Lo","连拍","速度优先连拍",
            "连拍 Mid","连拍 Mid 取景","连拍 Lo 取景");
    }
    private String look(long v){
        if(v>=0x101&&v<=0x106)return "自定 "+(v-0x100);
        // Some bodies enumerate from zero. Use the advertised list when available.
        if((entries.get(LOOK).options&1)!=0)v++;
        return select(v,"ST","PT","NT","VV","VV2","FL","IN","SH","BW","SE","FL2","FL3");
    }
    private String label(int code){
        long v=get(code);
        if(v==NA)return null;
        switch(code){
            case DRIVE:return drive(v);
            case LOOK:return look(v);
            case 0x500e:return select(v,"M","P","A","S");
            case 0xd20d:
                long num=v>>16,den=v&65535;
                return v==0?"BULB":v==0xffffffffL||den<=0||num<=0?null:num==1&&den>1?"1/"+den:number((double)num/den)+"s";
            case 0x5007:return v>0&&v<65533?"F"+number(v/100.0):null;
            case 0xd21e:case 0xd023:
                long iso=v&0xffffff;
                return iso==0xffffff||iso==0?"ISO AUTO":"ISO "+iso;
            case 0x5010:case 0xd200:
                if(Math.abs(v)>15000)return null;
                return String.format(Locale.ROOT,"%+.1f EV",v/1000.);
            case 0x500a:return select(v,"MF","AF-S","AF-C","AF-A","AF-D","DMF","PF");
            case 0x500b:return select(v,"平均","多重","中央重点","多点","点测光");
            case 0x5005:return select(v,"手动","自动","一键","日光","荧光灯","白炽灯","闪光灯");
            case 0xd22c:return v==1?"广域":v==2?"区":v==3?"中间":v>=0x101&&v<=0x103?"点 "+select(v-256,"S","M","L"):null;
            case 0xd20f:return v>0&&v<20000?v+" K":null;
            case 0xd218:case 0xd204:return v>=0&&v<=100?v+"%":null;
            case 0xd249:case 0xd257:return v>=0&&v<1000000?v+" 张":null;
            case 0xd268:return select(v,"原始","2M");
            case 0xd222:return v==0x11?"目的地＋拍摄装置":v==0x10?"仅拍摄装置":v==1?"仅限目的地":null;
            case 0xd26a:return select(v,"低","高");
            case 0xd215:return (v&0x8000)!=0?(v&0x7fff)+" 张待传":"等待拍摄";
            case GRID:return gridOn()==1?"开":gridOn()==0?"关":null;
            case GRID_TYPE:return gridKind()==1?"三分线":gridKind()==4?"方格":gridKind()==6?"对角线＋方格":null;
            default:return null;
        }
    }
    String bar(){
        StringBuilder s=new StringBuilder();
        line(s,"",label(0x500e));
        line(s,"",label(0xd20d));
        line(s,"",label(0x5007));
        line(s,"",label(0xd21e));
        line(s,"",label(0x5010));
        return s.toString();
    }
    private static void line(StringBuilder text,String prefix,String value){
        if(value==null)return;
        if(text.length()>0)text.append('\n');
        text.append(prefix).append(value);
    }
    String side(){
        StringBuilder s=new StringBuilder();
        line(s,"",label(DRIVE));
        line(s,"风格 ",label(LOOK));
        line(s,"",label(0x500a));
        line(s,"",label(0xd22c));
        line(s,"WB ",label(0x5005));
        line(s,"电量 ",label(label(0xd218)!=null?0xd218:0xd204));
        return s.toString();
    }
    String modes(){
        return mode(DRIVE,"驱动")+" · "+mode(LOOK,"风格");
    }
    private String mode(int code,String name){
        long value=get(code);
        if(value==NA)return name+"未提供";
        String translated=label(code);
        return name+" 0x"+Long.toHexString(value)+(translated==null?"":" "+translated);
    }
    private void append(StringBuilder s,int code,String title){
        Entry entry=entries.get(code);
        if(entry==null)return;
        String value=label(code);
        s.append(String.format(Locale.ROOT,"%04X  ",code));
        if(title!=null)s.append(title).append("    ");
        if(value!=null)s.append(value);
        else if(entry.text!=null)s.append(entry.text);
        else if(entry.value==NA)s.append("—");
        else s.append(entry.value).append("  (0x").append(Long.toHexString(entry.value).toUpperCase(Locale.ROOT)).append(")");
        s.append('\n');
    }
    String details(boolean codes){
        StringBuilder s=new StringBuilder();
        if(codes){
            for(int code:entries.keySet())if(!labels.containsKey(code))append(s,code,null);
        }else for(int code:labels.keySet())append(s,code,labels.get(code));
        return s.toString();
    }
}
