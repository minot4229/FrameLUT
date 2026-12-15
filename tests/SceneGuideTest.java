package studio.framelut;

import java.io.File;
import java.util.Arrays;

public final class SceneGuideTest {
    private static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    private static SceneGuide scene(int... colors){
        int[] pixels=new int[12*12];
        for(int i=0;i<pixels.length;i++)pixels[i]=colors[i%colors.length];
        int[] copy=pixels.clone();
        SceneGuide guide=SceneGuide.analyze(pixels,12,12);
        check(Arrays.equals(copy,pixels),"pixels modified");
        check(!guide.title.isEmpty()&&!guide.reason.isEmpty(),"missing scene explanation");
        check(guide.score(Look.ORIGINAL,"")<0,"original in recommendations");
        return guide;
    }
    private static int score(SceneGuide guide,String name){
        return guide.score(new Look(new File(name+".cube")),LibraryOrder.guess(name));
    }
    private static void prefer(SceneGuide guide,String first,String other){
        check(score(guide,first)>score(guide,other),guide.title+" expected "+first+" before "+other);
    }
    public static void main(String[] args){
        SceneGuide dark=scene(0xff0a0e19,0xff241d1c,0xff403154);
        prefer(dark,"CITY NIGHT","风光");
        check(dark.score(Look.preset(1),"电影")>dark.score(Look.preset(0),"胶片"),"cinema for night");
        SceneGuide park=scene(0xff558b37,0xff729a42,0xff777777,0xff447fac);
        prefer(park,"03 竹林7成 鼠尾草花园","银盐");
        check(park.score(new Look(new File("X.cube")),"风光")>score(park,"未知"),"custom style");
        prefer(scene(0xff387ed2,0xff5088aa,0x0049ff15),"07 倒影3成 理光 GR 青调","夜景");
        prefer(scene(0xffc3372f,0xff959482),"02 红墙5成 富士 Classic Chrome","竹林");
        prefer(scene(0xfff8f8f8,0xffdcdcdc),"04 白墙6成 日系空气","银盐");
        prefer(scene(0xff777777,0xff838383),"05 晨雾5成 薄雾","白墙");
        prefer(scene(0xff181818,0xffe7e7e7),"10 桥影10成 银盐质感","杏色胶片");
        prefer(scene(0xff101010,0xfff8f8f8,0xff965077),"06 逆光4成 金色阳光","银盐");
        prefer(scene(0xffcd956f),"金色阳光","人像");
        int[] portrait=new int[12*12];
        Arrays.fill(portrait,0xff4f9c5b);
        for(int y=3;y<9;y++)Arrays.fill(portrait,y*12+4,y*12+8,0xffcd956f);
        SceneGuide skin=SceneGuide.analyze(portrait,12,12);
        prefer(skin,"08 人像7成 自然肤色","03 竹林7成 鼠尾草花园");
        prefer(skin,"09 汉服3成 柯达 Portra 400","银盐");
        for(int y=3;y<9;y++)Arrays.fill(portrait,y*12+4,y*12+8,0xff9b8c79);
        check(SceneGuide.analyze(portrait,12,12)!=skin,"muted brown landscape mistaken for skin");
        prefer(scene(0x00000000),"01 全景5成 哈苏自然","青橙");
        check(SceneGuide.analyze(new int[]{0xff171717},1,1)==dark,"single dark pixel");
        try{SceneGuide.analyze(new int[2],2,2);throw new AssertionError("bad dimensions");}
        catch(IllegalArgumentException expected){}
        System.out.println("PASS: local scene colors, lighting, contrast, center tones, imported styles and immutable input");
    }
}
