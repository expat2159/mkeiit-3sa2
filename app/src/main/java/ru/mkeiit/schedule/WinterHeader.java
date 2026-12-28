package ru.mkeiit.schedule;
import android.graphics.*;
import android.graphics.drawable.Drawable;

final class WinterHeader extends Drawable {
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private void fir(Canvas c,float x,float y,float h,int color){
        p.setColor(color);
        for(int i=0;i<3;i++){
            float top=y-h+i*h*.23f, radius=h*(.19f+.065f*i);
            Path branch=new Path();
            branch.moveTo(x,top);branch.lineTo(x-radius,top+h*.54f);
            branch.lineTo(x+radius,top+h*.54f);branch.close();c.drawPath(branch,p);
        }
    }
    private Picture scene;
    @Override protected void onBoundsChange(Rect bounds){
        scene=null;
        if(bounds.isEmpty())return;
        scene=new Picture();
        record(scene.beginRecording(bounds.width(),bounds.height()));
        scene.endRecording();
    }
    @Override public void draw(Canvas canvas){
        if(scene!=null)canvas.drawPicture(scene);
    }
    private void record(Canvas c){
        int saved=c.save();
        float scale=getBounds().height()/80f,w=getBounds().width()/scale;
        c.scale(scale,scale);
        Path frame=new Path();frame.addRoundRect(0,0,w,80,15,15,Path.Direction.CW);c.clipPath(frame);
        p.setShader(new LinearGradient(0,0,w,80,0xff0a263b,0xff076855,Shader.TileMode.CLAMP));
        c.drawRect(0,0,w,80,p);p.setShader(null);
        java.util.Random random=new java.util.Random(27);
        for(int i=0;i<95;i++){
            float x=random.nextFloat()*w,y=random.nextFloat()*80;
            p.setColor(y>21 && y<59 && x>46?0x32ffffff:0xbfffffff);
            c.drawCircle(x,y,.4f+random.nextFloat()*.8f,p);
        }
        for(int i=0;i<w;i+=12)fir(c,i,82,10+random.nextFloat()*14,0x806dc4b0);
        p.setColor(0xffc7ebe6);c.drawOval(-40,69,w*.8f,97,p);
        p.setColor(0xffecfcff);c.drawOval(w*.32f,71,w+80,95,p);
        fir(c,26,73,53,0xff003d37);fir(c,26,70,50,0xff159577);
        int[] lights={0xffffca59,0xffff7169,0xff9effe1,0xfffff4d0};
        for(int i=0;i<9;i++){
            p.setColor(lights[i%4]);c.drawCircle(26+(i%3-1)*(4+i/1.5f),36+i*3.5f,1.9f,p);
        }
        Path star=new Path();
        for(int i=0;i<10;i++){
            double a=i*Math.PI/5;float r=i%2==0?7:3;
            float x=26+r*(float)Math.sin(a),y=20-r*(float)Math.cos(a);
            if(i==0)star.moveTo(x,y);else star.lineTo(x,y);
        }
        star.close();p.setColor(0xffffd477);c.drawPath(star,p);
        Path wire=new Path();
        for(int i=0;i<w;i++){
            float y=3+9*(float)Math.abs(Math.sin(i*Math.PI/90));
            if(i==0)wire.moveTo(i,y);else wire.lineTo(i,y);
        }
        p.setColor(0xff091f2f);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.6f);
        c.drawPath(wire,p);p.setStyle(Paint.Style.FILL);
        for(int i=9;i<w;i+=15){
            float y=6+9*(float)Math.abs(Math.sin(i*Math.PI/90));
            int color=lights[(i/15)%4];
            p.setColor(color);p.setAlpha(42);c.drawCircle(i,y,5,p);
            p.setColor(color);c.drawCircle(i,y,2.2f,p);
        }
        c.restoreToCount(saved);
    }
    public void setAlpha(int a){}
    public void setColorFilter(ColorFilter f){}
    public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
