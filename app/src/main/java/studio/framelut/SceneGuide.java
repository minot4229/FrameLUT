package studio.framelut;

import java.util.Locale;

/** Scene cues from a small, ungraded sRGB image. Ranking never opens a cube file. */
final class SceneGuide {
    final String title,reason;
    private final String[][] matches;

    // Prefer purpose-specific looks, then related palettes, then an alternative treatment.
    private SceneGuide(String title,String reason,String... groups){
        this.title=title;this.reason=reason;
        matches=new String[groups.length][];
        for(int i=0;i<groups.length;i++)matches[i]=groups[i].split("\\|");
    }
    private static final SceneGuide
        PORTRAIT=new SceneGuide("柔和肤色","中央偏肤色，优先保留自然肤色",
                "肤色|人像|肖像|portrait|skin","汉服|portra|柔和","杏色|暖调|胶片"),
        NIGHT=new SceneGuide("低光夜色","暗部较多，试试冷调和电影感",
                "夜景|夜色|night|霓虹|neon","青橙|电影|cine","青调|冷调|银盐"),
        GREEN=new SceneGuide("草木绿意","绿色占比高，试试柔和的草木色",
                "竹林|花园|森林|森系|green|forest","清新|风光|风景|全景|landscape","日系|冷调|富士"),
        BLUE=new SceneGuide("水天蓝调","蓝青色突出，试试通透的冷调",
                "倒影|海洋|蓝调|青调|ocean|blue|aqua","冷调|冷色|清新|风光|风景","青橙|全景|日系"),
        RED=new SceneGuide("朱红暖色","红色突出，试试胶片色调",
                "红墙|朱红|classic chrome","富士|杏色|胶片","复古|电影|全景"),
        WARM=new SceneGuide("金色暖光","橙黄偏多，试试暖调和胶片色",
                "金色|夕阳|日落|golden|sunset","暖调|暖色|杏色|warm","青橙|胶片|柯达"),
        BRIGHT=new SceneGuide("明亮高调","亮部较多，试试轻盈的浅色调",
                "白墙|空气|明亮|bright","日系|清新|薄雾|soft","杏色|全景|柔和"),
        MONO=new SceneGuide("黑白光影","色彩较淡，适合突出明暗线条",
                "银盐|黑白|单色|mono","徕卡|复古|桥影","电影|全景"),
        BACKLIT=new SceneGuide("强烈光影","明暗反差大，试试逆光和黑白",
                "逆光|backlight","银盐|黑白|单色|mono","青橙|电影|全景"),
        MIST=new SceneGuide("柔光雾感","反差偏低，试试柔和的层次",
                "晨雾|薄雾|mist|haze","柔和|空气|日系|soft","杏色|清新|胶片"),
        BALANCED=new SceneGuide("自然色彩","色彩较均衡，先试自然风格",
                "全景|哈苏自然|自然色|neutral|natural","风景|风光|清新|landscape","杏色|胶片|富士");

    int score(Look look,String style){
        if(look==Look.ORIGINAL)return -1;
        String tags=(look.name+" "+style).toLowerCase(Locale.ROOT);
        for(int i=0;i<matches.length;i++)
            for(String word:matches[i])if(tags.contains(word))return matches.length-i;
        return 0;
    }

    static SceneGuide analyze(int[] pixels,int width,int height){
        if(width<1||height<1||(long)width*height>pixels.length)throw new IllegalArgumentException("缩略图尺寸无效");
        int[] histogram=new int[256];
        int n=0,center=0,skin=0,centerSkin=0,green=0,blue=0,red=0,warm=0,colored=0;
        long light=0;
        for(int y=0,i=0;y<height;y++)for(int x=0;x<width;x++,i++){
            int pixel=pixels[i];
            if((pixel>>>24)<128)continue;
            int r=pixel>>16&255,g=pixel>>8&255,b=pixel&255;
            int luma=(54*r+183*g+19*b+128)>>8;
            n++;light+=luma;histogram[luma]++;
            boolean middle=x>=width/4&&x<width-width/4&&y>=height/6&&y<height-height/6;
            if(middle)center++;
            int high=Math.max(r,Math.max(g,b)),low=Math.min(r,Math.min(g,b));
            if(high-low<Math.max(14,high/7))continue;
            colored++;
            if(g>b+12&&g+5>=r)green++;
            else if(b>r+12&&b+8>=g)blue++;
            else if(r>g+20&&Math.abs(g-b)<(r-low)/3)red++;
            else if(r>=g&&g>b+4){
                warm++;
                // A small red/green difference also occurs in sand, grey-brown hills
                // and pale yellow sky. Avoid treating those as a portrait by default.
                if(r>=70&&r-g>=r*.12&&r-b<r*.56&&g-b<2*(r-g)){
                    skin++;
                    if(middle)centerSkin++;
                }
            }
        }
        if(n==0)return BALANCED;
        // Compare the center with its surroundings to distinguish localized skin tones
        // from a uniformly warm sunset.
        if(centerSkin>center*.20&&centerSkin>center*(skin/(double)n+.10))return PORTRAIT;
        double mean=light/(double)n;
        if(mean<62)return NIGHT;
        if(green>=n*.23&&green>=blue&&green>=warm&&green>=red)return GREEN;
        if(blue>=n*.23&&blue>=warm&&blue>=red)return BLUE;
        if(red>=n*.18&&red>=warm)return RED;
        if(warm>=n*.30)return WARM;
        if(mean>200)return BRIGHT;
        // A small number of blown highlights or black pixels should not dominate contrast.
        int lo=percentile(histogram,n/10),hi=percentile(histogram,n-1-n/10);
        if(hi-lo<45&&colored<n*.5)return MIST;
        if(colored<n*.10)return MONO;
        if(hi-lo>162)return BACKLIT;
        return BALANCED;
    }
    private static int percentile(int[] histogram,int rank){
        for(int i=0;i<histogram.length;i++)if((rank-=histogram[i])<0)return i;
        return 255;
    }
}
