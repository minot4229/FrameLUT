package studio.framelut;

import android.content.ClipData;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Set;

import static studio.framelut.Panel.*;

/** The manager's pinned looks, in the same order as the preview strip. */
final class QuickShelf extends LinearLayout {
    private final MainActivity a;
    private final Runnable onChanged;
    private final HorizontalScrollView viewport;
    private final LinearLayout strip;
    private final TextView title, hint;
    private final List<Look> items = new ArrayList<>();
    private final LinkedHashMap<String,ImageView> images = new LinkedHashMap<>();
    private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Drag active;
    private float pointer;
    private int before = -1;
    private boolean scrolling;
    private static final String MIME = "application/vnd.studio.framelut.look";

    private static final class Drag {
        final Look look;
        Drag(Look look) { this.look = look; }
    }

    QuickShelf(MainActivity a, Runnable onChanged) {
        super(a);
        this.a = a;
        this.onChanged = onChanged;
        setOrientation(VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setBackgroundColor(PANEL);
        setPadding(0, 0, 0, a.dp(4));
        LinearLayout top = a.add(this, a.group(false), MATCH, 28, 0);
        a.pad(top, 14, 0);
        title = a.add(top, a.label("", 13, TEXT, true), WRAP, MATCH, 0);
        a.gap(top, 8);
        hint = a.add(top, a.label("", 11, MUTED, false), 0, MATCH, 1);
        hint.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        a.ellipsis(hint);
        viewport = a.add(this, new HorizontalScrollView(a), MATCH, 66, 0);
        viewport.setHorizontalScrollBarEnabled(false);
        viewport.setOnScrollChangeListener((v,x,y,oldX,oldY)->a.scheduleLookIcons());
        viewport.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->a.scheduleLookIcons());
        viewport.setOverScrollMode(OVER_SCROLL_NEVER);
        strip = a.group(false);
        // Leave space after the last tile to drop at the end even when scrolled fully right.
        strip.setPadding(a.dp(9), 0, a.dp(32), 0);
        viewport.addView(strip, new FrameLayout.LayoutParams(WRAP, MATCH));
        setOnDragListener((v, e) -> handle(e));
        refresh();
    }

    boolean dragging() { return active != null; }
    void visibleLookIds(Set<String> ids){a.stripIds(viewport,images,ids);}
    void swatch(String id,android.graphics.Bitmap preview){
        ImageView image=images.get(id);
        if(image!=null)image.setImageBitmap(preview);
    }
    void refresh() {
        images.clear();
        items.clear();
        items.addAll(a.library.pinned());
        title.setText("快捷栏  " + items.size());
        strip.removeAllViews();
        tile(Look.ORIGINAL, true);
        for (Look l : items) tile(l, false);
        if (items.isEmpty()) {
            TextView empty = a.add(strip, a.label("＋  拖入 LUT", 12, MUTED, false), 108, 46, 0);
            empty.setGravity(Gravity.CENTER);
            empty.setBackground(a.box(BG, 9, SOFT));
        }
        updateHint();
        invalidate();
    }

    private void tile(Look l, boolean fixed) {
        LinearLayout tile = a.add(strip, a.group(true), 65, 64, 0);
        a.pad(tile, 5, 0);
        FrameLayout frame = a.add(tile, new FrameLayout(a), MATCH, 43, 0);
        ImageView image = new ImageView(a);
        images.put(l.id,image);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(a.box(SOFT, 7, 0));
        image.setClipToOutline(true);
        frame.addView(image, new FrameLayout.LayoutParams(MATCH, MATCH));
        ImageView preview = a.lookImages.get(l.id);
        Drawable src = preview == null ? null : preview.getDrawable();
        Drawable.ConstantState state = src == null ? null : src.getConstantState();
        if (state != null) image.setImageDrawable(state.newDrawable(getResources()));
        else image.setImageBitmap(a.sample(l));
        TextView name = a.add(tile, a.label(l.name, 11, fixed ? MUTED : TEXT, false), MATCH, 21, 0);
        a.ellipsis(name);
        name.setGravity(Gravity.CENTER);
        if (fixed) {
            tile.setContentDescription("原图，固定");
            return;
        }

        TextView remove = a.label("−", 14, TEXT, true);
        remove.setGravity(Gravity.CENTER);
        remove.setBackground(a.box(0xd4111316, 9, 0));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(a.dp(17), a.dp(17), Gravity.TOP | Gravity.END);
        p.topMargin = a.dp(2);
        p.setMarginEnd(a.dp(2));
        frame.addView(remove, p);
        a.action(tile, "移出快捷栏 " + l.name + "，长按排序", () -> {
            if (active != null) return;
            a.library.unpin(l);
            refresh();
            onChanged.run();
        });
        source(tile, l);
    }

    /** Bind only long press; the library retains its own normal click. */
    void source(View v, Look l) {
        if (Look.ORIGINAL.id.equals(l.id)) {
            v.setOnLongClickListener(null);
            v.setLongClickable(false);
            return;
        }
        v.setOnLongClickListener(view -> {
            if (active != null || !isAttachedToWindow()) return true;
            Drag local = new Drag(l);
            active = local;
            ClipData clip = new ClipData("FrameLUT", new String[]{MIME}, new ClipData.Item("LUT"));
            View.DragShadowBuilder shadow = new View.DragShadowBuilder(view) {
                final float scale = Math.min(1f, Math.min(a.dp(76f) / (float)Math.max(1, view.getWidth()),
                        a.dp(60f) / (float)Math.max(1, view.getHeight())));
                @Override public void onProvideShadowMetrics(Point size, Point touch) {
                    size.set(Math.max(1, Math.round(view.getWidth()*scale)), Math.max(1, Math.round(view.getHeight()*scale)));
                    touch.set(size.x/2, size.y-1);
                }
                @Override public void onDrawShadow(Canvas canvas) {
                    canvas.save();
                    canvas.scale(scale, scale);
                    view.draw(canvas);
                    canvas.restore();
                }
            };
            if (!view.startDragAndDrop(clip, shadow, local, 0)) finishDrag();
            return true;
        });
    }

    private boolean handle(DragEvent e) {
        if (active == null || e.getLocalState() != active) return false;
        switch (e.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED:
                updateHint();
                break;
            case DragEvent.ACTION_DRAG_LOCATION:
                pointer = e.getX();
                locate();
                if (!scrolling) {
                    scrolling = true;
                    postOnAnimation(edgeScroll);
                }
                break;
            case DragEvent.ACTION_DRAG_EXITED:
                leave();
                break;
            case DragEvent.ACTION_DROP:
                pointer = e.getX();
                locate();
                int index = before;
                Look moving = active.look;
                int old = position(moving);
                finishDrag();
                // place() accepts an insertion point in the original list, including its end.
                if (old >= 0 && (old == index || old + 1 == index)) return true;
                a.library.place(moving, index);
                refresh();
                onChanged.run();
                viewport.post(() -> reveal(moving));
                break;
            case DragEvent.ACTION_DRAG_ENDED:
                finishDrag();
                break;
        }
        return true;
    }

    private int position(Look look) {
        for (int i=0; i<items.size(); i++) if (items.get(i).id.equals(look.id)) return i;
        return -1;
    }

    private void reveal(Look look) {
        int i = position(look);
        if (i < 0) return;
        View tile = strip.getChildAt(i+1);
        int x = viewport.getScrollX();
        if (tile.getLeft() < x || tile.getRight() > x+viewport.getWidth())
            viewport.smoothScrollTo(tile.getLeft()-(viewport.getWidth()-tile.getWidth())/2, 0);
    }

    private void locate() {
        float x = pointer - viewport.getLeft() + viewport.getScrollX();
        int index = 0;
        while (index < items.size()) {
            View child = strip.getChildAt(index+1);
            if (x < child.getLeft()+child.getWidth()/2f) break;
            index++;
        }
        if (index != before) {
            before = index;
            updateHint();
        }
        invalidate();
    }

    private final Runnable edgeScroll = new Runnable() {
        @Override public void run() {
            scrolling = false;
            if (active == null || before < 0) return;
            int edge = a.dp(38);
            float left = pointer - viewport.getLeft(), right = viewport.getRight() - pointer;
            float delta = left < edge ? left-edge : right < edge ? edge-right : 0;
            if (delta == 0 || !viewport.canScrollHorizontally(delta < 0 ? -1 : 1)) return;
            int speed = Math.max(1, Math.round(a.dp(5) * Math.abs(delta) / edge));
            viewport.scrollBy(delta < 0 ? -speed : speed, 0);
            locate();
            scrolling = true;
            postOnAnimation(this);
        }
    };

    private void updateHint() {
        hint.setTextColor(active == null ? MUTED : ACCENT);
        if (active == null) hint.setText("长按拖入或排序  ·  点按移出");
        else if (before < 0) hint.setText("拖到下方色块之间");
        else {
            int old = position(active.look);
            int dest = before - (old >= 0 && old < before ? 1 : 0);
            hint.setText("松开放到第 " + (dest+1) + " 位");
        }
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (active == null || before < 0 || before > items.size()) return;
        float x = viewport.getLeft()+strip.getChildAt(before).getRight()-viewport.getScrollX();
        float r = a.dp(3);
        x = Math.max(r, Math.min(getWidth()-r, x));
        float y = viewport.getTop()+r;
        marker.setColor(ACCENT);
        canvas.drawRoundRect(x-a.dp(1.5f), y, x+a.dp(1.5f), viewport.getBottom()-r, r, r, marker);
        canvas.drawCircle(x, y, r, marker);
    }

    private void leave() {
        removeCallbacks(edgeScroll);
        scrolling = false;
        before = -1;
        updateHint();
        invalidate();
    }
    private void finishDrag() {
        active = null;
        leave();
    }
    @Override protected void onDetachedFromWindow() {
        finishDrag();
        super.onDetachedFromWindow();
    }
}
