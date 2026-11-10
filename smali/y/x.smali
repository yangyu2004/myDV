.class public final Ly/x;
.super Lt1/o;
.source "r8-map-id-a9865b84ca854aabc8efa3b6ab91a4d72c7f43f3dad3e5e7f1af8d3a0fd9c9b2"

# interfaces
.implements Ls2/n;


# instance fields
.field public final e:Lc0/i;

.field public f:Z

.field public g:Z

.field public h:Z


# direct methods
.method public constructor <init>(Lc0/i;)V
    .locals 0

    .line 1
    invoke-direct {p0}, Lt1/o;-><init>()V

    .line 2
    .line 3
    .line 4
    iput-object p1, p0, Ly/x;->e:Lc0/i;

    .line 5
    .line 6
    return-void
.end method


# virtual methods
.method public final draw(Lc2/c;)V
    .locals 14

    move-object v0, p1
    check-cast v0, Ls2/h0;

    # MOD v2.1: 只有聚焦(h)才画光标;悬停(g)回到原版半透明遮罩
    iget-boolean v1, p0, Ly/x;->h:Z
    if-eqz v1, :cond_normal

    iget-object v1, v0, Ls2/h0;->e:Lc2/b;
    iget-object v2, v1, Lc2/b;->e:Lc2/a;
    iget-object v12, v2, Lc2/a;->c:La2/w;
    iget-object v1, v1, Lc2/b;->f:Landroidx/recyclerview/widget/c;
    invoke-virtual {v1}, Landroidx/recyclerview/widget/c;->G()J
    move-result-wide v2
    const/16 v1, 0x20
    ushr-long v4, v2, v1
    long-to-int v1, v4
    invoke-static {v1}, Ljava/lang/Float;->intBitsToFloat(I)F
    move-result v1
    long-to-int v2, v2
    invoke-static {v2}, Ljava/lang/Float;->intBitsToFloat(I)F
    move-result v2
    const/4 v3, 0x0
    cmpl-float v4, v1, v3
    if-lez v4, :cond_unscaled
    cmpl-float v3, v2, v3
    if-gtz v3, :cond_scale

:cond_unscaled
    invoke-virtual {v0}, Ls2/h0;->b()V
    return-void

:cond_scale
    const/high16 v3, 0x3f000000    # 0.5f
    mul-float/2addr v1, v3
    mul-float/2addr v2, v3
    invoke-interface {v12}, La2/w;->g()V
    invoke-interface {v12, v1, v2}, La2/w;->o(FF)V
    const v3, 0x3f8ccccd    # 1.10f
    invoke-interface {v12, v3, v3}, La2/w;->b(FF)V
    neg-float v1, v1
    neg-float v2, v2
    invoke-interface {v12, v1, v2}, La2/w;->o(FF)V
    invoke-virtual {v0}, Ls2/h0;->b()V
    move-object v1, v0

    # MOD v2.1: 边框宽 6.6dp、圆角 8dp 按屏幕密度换算(原为裸像素 10px/12px)
    const v3, 0x40d33333    # 6.6f dp
    invoke-virtual {v1, v3}, Ls2/h0;->L(F)F
    move-result v7
    new-instance v6, Lc2/i;
    const/4 v8, 0x0
    const/4 v9, 0x0
    const/4 v10, 0x0
    const/16 v11, 0x1e
    invoke-direct/range {v6 .. v11}, Lc2/i;-><init>(FFIII)V
    move-object v10, v6
    const/high16 v3, 0x41000000    # 8.0f dp
    invoke-virtual {v1, v3}, Ls2/h0;->L(F)F
    move-result v3
    invoke-static {v3}, Ljava/lang/Float;->floatToRawIntBits(F)I
    move-result v3
    int-to-long v8, v3
    const-wide v6, 0xffffffffL
    and-long/2addr v8, v6
    const/16 v3, 0x20
    shl-long v4, v8, v3
    or-long/2addr v8, v4    # CornerRadius(r, r) 打包为 (x<<32)|y
    const/4 v11, 0x6
    const-wide/16 v6, 0x0
    const-wide/16 v4, 0x0
    sget-wide v2, La2/y;->d:J
    invoke-static/range {v1 .. v11}, La2/s0;->r(Lc2/e;JJJJLc2/i;I)V
    invoke-interface {v12}, La2/w;->p()V
    return-void

:cond_normal
    invoke-virtual {v0}, Ls2/h0;->b()V

    iget-boolean v1, p0, Ly/x;->f:Z

    if-eqz v1, :cond_ret

    sget-wide v1, La2/y;->b:J

    const v3, 0x3e99999a    # 0.3f

    invoke-static {v1, v2, v3}, La2/y;->c(JF)J

    move-result-wide v1

    iget-object p1, v0, Ls2/h0;->e:Lc2/b;

    iget-object p1, p1, Lc2/b;->f:Landroidx/recyclerview/widget/c;

    invoke-virtual {p1}, Landroidx/recyclerview/widget/c;->G()J

    move-result-wide v5

    const/16 v7, 0x7a

    const-wide/16 v3, 0x0

    invoke-static/range {v0 .. v7}, La2/s0;->p(Lc2/e;JJJI)V

:cond_ret
    return-void
.end method

.method public final onAttach()V
    .locals 4

    .line 1
    invoke-virtual {p0}, Lt1/o;->getCoroutineScope()Lf7/u;

    .line 2
    .line 3
    .line 4
    move-result-object v0

    .line 5
    new-instance v1, La0/s1;

    .line 6
    .line 7
    const/16 v2, 0xe

    .line 8
    .line 9
    const/4 v3, 0x0

    .line 10
    invoke-direct {v1, p0, v3, v2}, La0/s1;-><init>(Ljava/lang/Object;Lj6/c;I)V

    .line 11
    .line 12
    .line 13
    const/4 v2, 0x3

    .line 14
    invoke-static {v0, v3, v1, v2}, Lf7/x;->s(Lf7/u;Lj6/g;Lu6/p;I)Lf7/o1;

    .line 15
    .line 16
    .line 17
    return-void
.end method

.method public final synthetic onMeasureResultChanged()V
    .locals 0

    .line 1
    return-void
.end method
