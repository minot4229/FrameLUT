package studio.framelut;

public final class BubbleLensTest {
    private static final float ROW=(float)(Math.sqrt(3)/2);
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}

    private static void exercise(int width,int height,float density,float zoom){
        String size=width+"x"+height+" zoom="+zoom;
        BubbleLens lens=new BubbleLens(width,height,density,zoom);
        check(Float.isFinite(lens.step)&&lens.step>0,"grid step "+size);
        check(lens.project(0,0)&&Math.abs(lens.x-width*.5f)<=1&&Math.abs(lens.y-height*.5f)<=1,
                "center displaced "+size);
        float center=lens.diameter;
        for(int i=0;i<6;i++){
            float dx=(float)Math.cos(i*Math.PI/3),dy=(float)Math.sin(i*Math.PI/3);
            check(lens.project(dx,dy)&&lens.diameter>0&&lens.diameter<center,"first ring "+i+" "+size);
        }
        // Follow each ray separately because the distance to an edge depends on direction.
        for(int i=0;i<16;i++){
            float dx=(float)Math.cos(i*Math.PI/8),dy=(float)Math.sin(i*Math.PI/8);
            float previous=center;
            for(float t=.25f;t<=20;t+=.25f){
                if(!lens.project(t*dx,t*dy))break;
                check(lens.diameter>0&&lens.diameter<=previous+.01f,"size increased at "+t+" "+size);
                previous=lens.diameter;
            }
            check(previous<center,"no shrinkage "+size);
            check(!lens.project(1000*dx,1000*dy),"distant bubble visible "+size);
        }
        // Pan a staggered hexagonal grid across the center in sub-cell increments.
        for(int frame=0;frame<=16;frame++){
            float shift=frame/16f;
            int visible=0;
            for(int row=-16;row<=16;row++)for(int col=-16;col<=16;col++){
                float dx=col+(row&1)*.5f-shift,dy=(row+shift)*ROW;
                if(!lens.project(dx,dy))continue;
                visible++;
                float r=lens.diameter*.5f;
                if(!(r>0&&lens.diameter<=center+.01f&&lens.x-r>=-1&&lens.x+r<=width+1
                        &&lens.y-r>=-1&&lens.y+r<=height+1))
                    throw new AssertionError("invalid bubble "+dx+","+dy+" at "+size+" center="+lens.x+","+lens.y+" radius="+r);
            }
            check(visible>0,"empty viewport "+size);
        }
    }
    public static void main(String[] args){
        for(float zoom:new float[]{.8f,1f,1.2f}){
            exercise(1080,2136,3f,zoom);
            exercise(2136,1080,3f,zoom);
            exercise(801,801,2f,zoom);
            exercise(320,568,1f,zoom);
        }
        System.out.println("PASS: bubble lens center, radial falloff, culling and complete circles while panning");
    }
}
