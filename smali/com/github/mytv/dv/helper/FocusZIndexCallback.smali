.class public final Lcom/github/mytv/dv/helper/FocusZIndexCallback;
.super Ljava/lang/Object;
.source "FocusZIndexCallback.kt"

# interfaces
.implements Lu6/l;


# instance fields
.field public final e:I

.field public final f:Ljava/lang/Object;

.field public final g:Ljava/lang/Object;


# direct methods
.method public constructor <init>(ILjava/lang/Object;Ljava/lang/Object;)V
    .locals 0

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    iput p1, p0, Lcom/github/mytv/dv/helper/FocusZIndexCallback;->e:I

    iput-object p2, p0, Lcom/github/mytv/dv/helper/FocusZIndexCallback;->f:Ljava/lang/Object;

    iput-object p3, p0, Lcom/github/mytv/dv/helper/FocusZIndexCallback;->g:Ljava/lang/Object;

    return-void
.end method


# virtual methods
.method public final invoke(Ljava/lang/Object;)Ljava/lang/Object;
    .locals 5

    iget v0, p0, Lcom/github/mytv/dv/helper/FocusZIndexCallback;->e:I

    const/16 v1, 0x61

    if-ne v0, v1, :cond_place

    check-cast p1, Ly1/b0;

    invoke-virtual {p1}, Ly1/b0;->a()Z

    move-result v0

    invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;

    move-result-object v0

    iget-object v1, p0, Lcom/github/mytv/dv/helper/FocusZIndexCallback;->f:Ljava/lang/Object;

    check-cast v1, Lf1/f1;

    invoke-interface {v1, v0}, Lf1/f1;->setValue(Ljava/lang/Object;)V

    sget-object v0, Lf6/x;->a:Lf6/x;

    return-object v0

    :cond_place
    check-cast p1, Lq2/g1;

    iget-object v0, p0, Lcom/github/mytv/dv/helper/FocusZIndexCallback;->f:Ljava/lang/Object;

    check-cast v0, Lq2/h1;

    iget-object v1, p0, Lcom/github/mytv/dv/helper/FocusZIndexCallback;->g:Ljava/lang/Object;

    check-cast v1, Ljava/lang/Float;

    invoke-virtual {v1}, Ljava/lang/Float;->floatValue()F

    move-result v1

    invoke-static {v0, p1}, Lq2/g1;->b(Lq2/h1;Lq2/g1;)V

    iget-wide v2, v0, Lq2/h1;->i:J

    const/4 v4, 0x0

    invoke-virtual {v0, v2, v3, v1, v4}, Lq2/h1;->e0(JFLu6/l;)V

    sget-object v0, Lf6/x;->a:Lf6/x;

    return-object v0
.end method
