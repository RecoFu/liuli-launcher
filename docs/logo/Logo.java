import java.awt.*; import java.awt.font.*; import java.awt.geom.*; import java.awt.image.*; import java.io.File; import java.util.*; import javax.imageio.ImageIO;
public class Logo {
  static BufferedImage img(int w,int h){ return new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB_PRE); }
  static Graphics2D g(BufferedImage b){ Graphics2D g=b.createGraphics(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,RenderingHints.VALUE_FRACTIONALMETRICS_ON); g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,RenderingHints.VALUE_STROKE_PURE); return g; }
  static void box(int[] s,int[] d,int w,int h,int r,boolean horiz){
    int n=horiz?w:h, m=horiz?h:w;
    for(int j=0;j<m;j++){ long a=0,rr=0,gg=0,bb=0; int cnt=2*r+1;
      for(int k=-r;k<=r;k++){ int i=Math.max(0,Math.min(n-1,k)); int p=s[horiz?j*w+i:i*w+j]; a+=p>>>24; rr+=(p>>16)&255; gg+=(p>>8)&255; bb+=p&255; }
      for(int i=0;i<n;i++){ d[horiz?j*w+i:i*w+j]=(int)(a/cnt)<<24|(int)(rr/cnt)<<16|(int)(gg/cnt)<<8|(int)(bb/cnt);
        int o=Math.max(0,i-r), e=Math.min(n-1,i+r+1); int po=s[horiz?j*w+o:o*w+j], pe=s[horiz?j*w+e:e*w+j];
        a+=(pe>>>24)-(po>>>24); rr+=((pe>>16)&255)-((po>>16)&255); gg+=((pe>>8)&255)-((po>>8)&255); bb+=(pe&255)-(po&255); } } }
  static BufferedImage blur(BufferedImage src,double sigma){ int w=src.getWidth(),h=src.getHeight(); int[] a=src.getRGB(0,0,w,h,null,0,w); 
    // 預乘
    for(int i=0;i<a.length;i++){ int p=a[i],al=p>>>24; a[i]=al<<24|(((p>>16)&255)*al/255)<<16|(((p>>8)&255)*al/255)<<8|((p&255)*al/255); }
    int[] b=new int[a.length]; int r=Math.max(1,(int)Math.round(sigma*0.92));
    for(int k=0;k<3;k++){ box(a,b,w,h,r,true); box(b,a,w,h,r,false); }
    for(int i=0;i<a.length;i++){ int p=a[i],al=p>>>24; if(al>0) a[i]=al<<24|Math.min(255,((p>>16)&255)*255/al)<<16|Math.min(255,((p>>8)&255)*255/al)<<8|Math.min(255,(p&255)*255/al); }
    BufferedImage o=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB); o.setRGB(0,0,w,h,a,0,w); return o; }
  static void satur(BufferedImage b,float sat,float br){ int w=b.getWidth(),h=b.getHeight(); int[] a=b.getRGB(0,0,w,h,null,0,w);
    for(int i=0;i<a.length;i++){ int p=a[i]; float r=(p>>16)&255,g=(p>>8)&255,bl=p&255; float l=0.2126f*r+0.7152f*g+0.0722f*bl;
      r=(l+(r-l)*sat)*br; g=(l+(g-l)*sat)*br; bl=(l+(bl-l)*sat)*br;
      a[i]=(p&0xff000000)|c(r)<<16|c(g)<<8|c(bl); } b.setRGB(0,0,w,h,a,0,w); }
  static int c(float v){ return Math.max(0,Math.min(255,Math.round(v))); }
  static Color col(int rgb,double a){ return new Color((rgb>>16)&255,(rgb>>8)&255,rgb&255,(int)Math.round(a*255)); }
  static double S; static BufferedImage cv; static int W,H;
  static Shape tileShape(double x,double y,double s,double deg){ RoundRectangle2D rr=new RoundRectangle2D.Double(x,y,s,s,s*0.6,s*0.6);
    AffineTransform t=new AffineTransform(); t.scale(S,S); t.rotate(Math.toRadians(deg),x+s/2,y+s/2); return t.createTransformedShape(rr); }
  // 內側的光：整片塗色、挖掉偏移後的形狀、糊掉、只留在形狀裡
  static void inset(Shape sh,double dx,double dy,double bl,double grow,Color c){ BufferedImage L=img(W,H); Graphics2D q=g(L); q.setColor(c); q.fillRect(0,0,W,H);
    Rectangle2D b=sh.getBounds2D(); AffineTransform t=new AffineTransform(); t.translate(dx*S,dy*S); double k=(b.getWidth()+2*grow*S)/b.getWidth(); t.translate(b.getCenterX(),b.getCenterY()); t.scale(k,k); t.translate(-b.getCenterX(),-b.getCenterY());
    q.setComposite(AlphaComposite.DstOut); q.setColor(Color.BLACK); q.fill(t.createTransformedShape(sh)); q.dispose();
    BufferedImage B=blur(L,bl*S/2); Graphics2D G=g(cv); G.setClip(sh); G.drawImage(B,0,0,null); G.dispose(); }
  static void tile(double x,double y,double s,double deg){ Shape sh=tileShape(x,y,s,deg);
    // 影子
    BufferedImage L=img(W,H); Graphics2D q=g(L); q.translate(0,16*S*s/170); q.setColor(col(0x5a0050,0.30)); q.fill(sh); q.dispose();
    Graphics2D G=g(cv); G.drawImage(blur(L,20*S*s/170),0,0,null); G.dispose();
    // 毛玻璃：底下的畫面糊掉、加飽和
    BufferedImage back=blur(cv,18*S*s/170); satur(back,1.7f,1.08f);
    G=g(cv); G.setClip(sh); G.drawImage(back,0,0,null);
    Rectangle2D b=sh.getBounds2D(); G.setPaint(new GradientPaint((float)b.getMinX(),(float)b.getMinY(),col(0xffffff,0.42),(float)b.getMaxX(),(float)b.getMaxY(),col(0xffffff,0.10))); G.fill(sh); G.dispose();
    double k=s/170;
    inset(sh, 8*k, 8*k,18*k,-1*k,col(0xffffff,0.85));      // 左上的亮
    inset(sh,-9*k,-9*k,16*k,-1*k,col(0x00e1ff,0.75));      // 右下的青（色散）
    inset(sh, 9*k,-4*k,16*k,-3*k,col(0xff3296,0.60));      // 左下的桃紅（色散）
    G=g(cv); G.setColor(col(0xffffff,0.75)); G.setStroke(new BasicStroke((float)(1.6*S*Math.max(k,0.8)))); 
    Shape in=tileShape(x+0.8,y+0.8,s-1.6,deg); G.draw(in); G.dispose(); }
  static void bg(double w,double h){ Graphics2D G=g(cv);
    G.setPaint(new LinearGradientPaint(0,0,(float)(w*S),(float)(h*S),new float[]{0f,0.38f,0.70f,1f},new Color[]{new Color(0xffe45c),new Color(0xff8a3d),new Color(0xff3f8e),new Color(0x8a4dff)})); G.fillRect(0,0,W,H); G.dispose(); }
  static void blob(double x,double y,double d,int rgb){ Graphics2D G=g(cv); G.scale(S,S); G.setColor(new Color(rgb)); G.fill(new Ellipse2D.Double(x,y,d,d)); G.dispose(); }
  static Font pick(String[] names,int style,float size){ Set<String> have=new HashSet<>(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
    for(String n:names) if(have.contains(n)){ System.out.println("font: "+n); return new Font(n,style,1).deriveFont(size); } return new Font(Font.SANS_SERIF,style,1).deriveFont(size); }
  static void text(String s,Font f,double x,double base,double track,double shBlur){ Map<TextAttribute,Object> m=new HashMap<>(); m.put(TextAttribute.TRACKING,(float)track); m.put(TextAttribute.KERNING,TextAttribute.KERNING_ON); Font ff=f.deriveFont(m);
    BufferedImage L=img(W,H); Graphics2D q=g(L); q.scale(S,S); q.setFont(ff); q.setColor(col(0x780050,0.34)); q.drawString(s,(float)x,(float)(base+6*shBlur/24)); q.dispose();
    Graphics2D G=g(cv); G.drawImage(blur(L,shBlur*S/2),0,0,null); G.scale(S,S); G.setFont(ff); G.setColor(Color.WHITE); G.drawString(s,(float)x,(float)base); G.dispose(); }
  static BufferedImage down(BufferedImage s,int w,int h){ BufferedImage cur=s; while(cur.getWidth()/2>=w){ BufferedImage n=new BufferedImage(cur.getWidth()/2,cur.getHeight()/2,BufferedImage.TYPE_INT_ARGB); Graphics2D q=n.createGraphics(); q.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR); q.drawImage(cur,0,0,n.getWidth(),n.getHeight(),null); q.dispose(); cur=n; }
    if(cur.getWidth()==w) return cur; BufferedImage n=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB); Graphics2D q=n.createGraphics(); q.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC); q.drawImage(cur,0,0,w,h,null); q.dispose(); return n; }
  public static void main(String[] a) throws Exception { String out=a[0];
    // ---- 橫幅：設計座標 640×360，4 倍算 ----
    S=4; W=2560; H=1440; cv=new BufferedImage(W,H,BufferedImage.TYPE_INT_ARGB); bg(640,360);
    blob(40,150,170,0x3d2bff); blob(190,40,120,0x00e0c6);
    tile(64,60,170,-10); tile(140,128,170,8);
    Font en=pick(new String[]{"Outfit ExtraBold","Outfit","Century Gothic","Segoe UI Black","Segoe UI"},Font.BOLD,118f);
    Font zh=pick(new String[]{"Noto Sans TC Black","Microsoft JhengHei UI","Microsoft JhengHei"},Font.BOLD,27f);
    text("liuli",en,348,206,-0.02,24); text(new String(new char[]{0x7409,0x7483})+" Launcher",zh,353,256,0.06,14);
    ImageIO.write(down(cv,1280,720),"png",new File(out,"banner-1280.png")); ImageIO.write(down(cv,320,180),"png",new File(out,"banner.png"));
    // ---- 圖示：設計座標 200×200 ----
    S=9.6; W=1920; H=1920; cv=new BufferedImage(W,H,BufferedImage.TYPE_INT_ARGB); bg(200,200);
    blob(14,92,96,0x3d2bff); blob(108,16,70,0x00e0c6); tile(26,24,104,-10); tile(72,72,104,8);
    BufferedImage m=new BufferedImage(W,H,BufferedImage.TYPE_INT_ARGB); Graphics2D q=g(m); q.fill(new RoundRectangle2D.Double(0,0,W,H,W*0.46,W*0.46)); q.setComposite(AlphaComposite.SrcIn); q.drawImage(cv,0,0,null); q.dispose();
    ImageIO.write(down(m,960,960),"png",new File(out,"icon-960.png")); ImageIO.write(down(m,192,192),"png",new File(out,"icon.png")); }
}
