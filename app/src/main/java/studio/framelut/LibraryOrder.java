package studio.framelut;

import java.nio.charset.Charset;
import java.text.Collator;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Ordering and name-based suggestions for LUTs. The original image is outside this list. */
final class LibraryOrder {
    private LibraryOrder(){}

    enum Group {
        NONE("不分组"), STYLE("风格"), DAY("添加日期"), MONTH("添加月份"),
        FREQUENCY("使用频率"), FAVORITE("收藏状态"), ORIGIN("来源"), INITIAL("首字母");
        final String label;
        Group(String label){this.label=label;}
        @Override public String toString(){return label;}
    }
    enum Sort {
        USES("使用次数"), NAME("名称"), ADDED("添加时间"), LAST("最近使用"), STYLE("风格");
        final String label;
        Sort(String label){this.label=label;}
        @Override public String toString(){return label;}
    }

    static final class Item {
        final String id,name,style,origin;
        final long added,last;
        final int uses;
        final boolean favorite;
        Item(String id,String name,String style,String origin,long added,long last,int uses,boolean favorite){
            this.id=id;
            this.name=name==null?"":name;
            this.style=style==null||style.trim().isEmpty()?UNKNOWN:style.trim();
            this.origin=origin==null||origin.trim().isEmpty()?NO_ORIGIN:origin.trim();
            this.added=added;
            this.last=last;
            this.uses=uses;
            this.favorite=favorite;
        }
    }

    private static final String UNKNOWN="未分类",NO_ORIGIN="未知来源",NO_DATE="未知日期";
    // Specific brands and film stocks take priority over generic descriptions.
    // Match Latin tokens at letter boundaries so "marriage" never matches ARRI.
    private static final String[][] RULES={
        {"阿莱","阿莱|阿萊","arri(?:alexa|logc|widegamut)?|alexa(?:mini)?|log[ _-]?c[34]"},
        {"松下","松下","panasonic|lumix|v[-_]log(?:l)?"},
        {"宝丽来胶片","宝丽来|宝利来|寶麗來|拍立得","polaroid|polacolor|instax"},
        {"富士","富士","fuji(?:film|color|chrome)?|velvia|provia|astia|acros|eterna"},
        {"柯达","柯达|柯達","kodak(?:color|vision|portra)?|kodachrome|portra|ektar|ektachrome|gold[ _-]?200|vision[ _-]?3"},
        {"索尼","索尼","sony|s[-_ ]?log[23]|s[-_ ]?cinetone"},
        {"佳能","佳能","canon|c[-_ ]?log[23]"},
        {"尼康","尼康","nikon|n[-_]log"},
        {"徕卡","徕卡|徠卡","leica"},
        {"黑白","黑白|单色","b[ &/_-]*w|black[ &_-]*(?:and[ _-]*)?white|monochrome|mono|gr[ae]yscale"},
        {"电影","电影|電影|院线","cinema(?:tic)?|cine|movie|film[ _-]?look"},
        {"胶片","胶片|膠片|底片|负片|反转片","film|analog|analogue"},
        {"人像","人像|肖像","portrait|skin[ _-]?tone"},
        {"风光","风光|风景|風景","landscape"},
        {"夜景","夜景","night"},
        {"复古","复古|復古|怀旧","vintage|retro"},
        {"日系","日系","japanese"},
        {"清新","清新","fresh"},
        {"暖调","暖调|暖色","warm"},
        {"冷调","冷调|冷色","cool"},
        {"青橙","青橙|橙青","teal[ &_-]*(?:and[ _-]*)?orange"}
    };
    static final String[] STYLES=new String[RULES.length+1];
    private static final Pattern[] MATCH=new Pattern[RULES.length];
    private static final Pattern CAMEL=Pattern.compile("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    static {
        for(int i=0;i<RULES.length;i++){
            STYLES[i]=RULES[i][0];
            MATCH[i]=Pattern.compile(RULES[i][1]+"|(?<![a-z])(?:"+RULES[i][2]+")(?![a-z])");
        }
        STYLES[RULES.length]=UNKNOWN;
    }
    static String guess(String name){
        if(name==null)return UNKNOWN;
        String normalized=Normalizer.normalize(name,Normalizer.Form.NFKC);
        String words=CAMEL.matcher(normalized).replaceAll(" ").toLowerCase(Locale.ROOT);
        for(int i=0;i<MATCH.length;i++)if(MATCH[i].matcher(words).find())return STYLES[i];
        return UNKNOWN;
    }

    /** The destination is measured against the original list, including the dragged item. */
    static List<String> place(List<String> order,String id,int beforeIndex){
        int target=Math.max(0,Math.min(beforeIndex,order.size()));
        LinkedHashSet<String> out=new LinkedHashSet<>();
        int i=0;
        for(String other:order){
            if(i++==target)out.add(id);
            if(!id.equals(other))out.add(other);
        }
        if(target==order.size())out.add(id);
        return new ArrayList<>(out);
    }

    private static final String[] FREQUENCIES={"常用（≥10 次）","偶尔使用（2–9 次）","使用过 1 次","未使用"};
    private static final String[] FAVORITES={"已收藏","未收藏"};
    private static final Charset GB=Charset.forName("GB2312");
    private static final String PINYIN="ABCDEFGHJKLMNOPQRSTWXYZ";
    // First GB2312 level-one character of each pinyin initial. Other characters go under #.
    private static final int[] START={
        0xb0a1,0xb0c5,0xb2c1,0xb4ee,0xb6ea,0xb7a2,0xb8c1,0xb9fe,0xbbf7,0xbfa6,0xc0ac,
        0xc2e8,0xc4c3,0xc5b6,0xc5be,0xc6da,0xc8bb,0xc8f6,0xcbfa,0xcdda,0xcef4,0xd1b9,0xd4d1
    };
    private static String initial(String name){
        String s=Normalizer.normalize(name.trim(),Normalizer.Form.NFKC);
        if(s.isEmpty())return "#";
        char c=Character.toUpperCase(s.charAt(0));
        if(c>='A'&&c<='Z')return String.valueOf(c);
        if(Character.isDigit(c))return "0–9";
        if(c=='徕'||c=='徠')return "L";
        byte[] bytes=String.valueOf(c).getBytes(GB);
        if(bytes.length==2){
            int code=((bytes[0]&255)<<8)|(bytes[1]&255);
            if(code<=0xd7f9)for(int i=START.length-1;i>=0;i--)
                if(code>=START[i])return String.valueOf(PINYIN.charAt(i));
        }
        return "#";
    }

    private static String header(Item item,Group group,SimpleDateFormat date){
        switch(group){
            case STYLE:return item.style;
            case DAY:case MONTH:return item.added>0?date.format(new Date(item.added)):NO_DATE;
            case FREQUENCY:return FREQUENCIES[item.uses>=10?0:item.uses>=2?1:item.uses==1?2:3];
            case FAVORITE:return FAVORITES[item.favorite?0:1];
            case ORIGIN:return item.origin;
            case INITIAL:return initial(item.name);
            default:return "";
        }
    }
    private static int rank(Group group,String name){
        switch(group){
            case DAY:case MONTH:return name.equals(NO_DATE)?1:0;
            case FAVORITE:return name.equals(FAVORITES[0])?0:1;
            case FREQUENCY:
                for(int i=0;i<FREQUENCIES.length;i++)if(name.equals(FREQUENCIES[i]))return i;
                return FREQUENCIES.length;
            case STYLE:
                if(name.equals(UNKNOWN))return STYLES.length;
                for(int i=0;i<STYLES.length;i++)if(name.equals(STYLES[i]))return i;
                return STYLES.length-1;
            case ORIGIN:return name.equals(NO_ORIGIN)?2:name.equals("内置")?0:1;
            case INITIAL:return name.equals("#")?2:name.equals("0–9")?1:0;
            default:return 0;
        }
    }

    private static boolean digit(char c){return c>='0'&&c<='9';}
    /** Compare numerical runs by significant length, avoiding integer overflow. */
    private static int natural(String a,String b,Collator words){
        int i=0,j=0,zeroTie=0;
        while(i<a.length()&&j<b.length()){
            boolean number=digit(a.charAt(i));
            if(number!=digit(b.charAt(j)))return number?-1:1;
            int x=i,y=j;
            while(i<a.length()&&digit(a.charAt(i))==number)i++;
            while(j<b.length()&&digit(b.charAt(j))==number)j++;
            int cmp;
            if(number){
                if(zeroTie==0)zeroTie=Integer.compare(i-x,j-y);
                while(x<i&&a.charAt(x)=='0')x++;
                while(y<j&&b.charAt(y)=='0')y++;
                cmp=Integer.compare(i-x,j-y);
                if(cmp==0)cmp=a.substring(x,i).compareTo(b.substring(y,j));
            }else cmp=words.compare(a.substring(x,i),b.substring(y,j));
            if(cmp!=0)return cmp;
        }
        int byLength=Integer.compare(a.length()-i,b.length()-j);
        return byLength!=0?byLength:zeroTie;
    }

    static LinkedHashMap<String,List<Item>> sections(List<Item> items,Group group,Sort sort,boolean descending){
        Collator words=Collator.getInstance(Locale.CHINA);
        words.setStrength(Collator.SECONDARY);
        Comparator<String> names=(a,b)->natural(a,b,words);
        Comparator<String> headers=Comparator.comparingInt((String s)->rank(group,s))
                .thenComparing(group==Group.DAY||group==Group.MONTH?Comparator.reverseOrder():names)
                .thenComparing(Comparator.naturalOrder());
        Map<String,List<Item>> grouped=new TreeMap<>(headers);
        SimpleDateFormat date=group==Group.DAY||group==Group.MONTH
                ?new SimpleDateFormat(group==Group.DAY?"yyyy年MM月dd日":"yyyy年MM月",Locale.CHINA):null;
        for(Item item:items)grouped.computeIfAbsent(header(item,group,date),k->new ArrayList<>()).add(item);
        Comparator<Item> primary;
        switch(sort){
            case USES:primary=Comparator.comparingInt(i->i.uses);break;
            case ADDED:primary=Comparator.comparingLong(i->i.added);break;
            case LAST:primary=Comparator.comparingLong(i->i.last);break;
            case STYLE:primary=Comparator.comparing(i->i.style,names);break;
            default:primary=Comparator.comparing(i->i.name,names);
        }
        if(descending)primary=primary.reversed();
        // Ties remain predictable when the user flips the primary direction.
        Comparator<Item> order=primary.thenComparing(i->i.name,names).thenComparing(i->i.id);
        for(List<Item> section:grouped.values())section.sort(order);
        return new LinkedHashMap<>(grouped);
    }
}
