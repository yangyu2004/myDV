.class public final Lo5/i0;
.super Ll6/i;
.source "r8-map-id-a9865b84ca854aabc8efa3b6ab91a4d72c7f43f3dad3e5e7f1af8d3a0fd9c9b2"

# interfaces
.implements Lu6/p;


# instance fields
.field public final synthetic g:Z

.field public final synthetic h:Landroid/content/Context;


# direct methods
.method public constructor <init>(ZLandroid/content/Context;Lj6/c;)V
    .locals 0

    iput-boolean p1, p0, Lo5/i0;->g:Z

    iput-object p2, p0, Lo5/i0;->h:Landroid/content/Context;

    const/4 p1, 0x2

    invoke-direct {p0, p1, p3}, Ll6/i;-><init>(ILj6/c;)V

    return-void
.end method


# virtual methods
.method public final create(Ljava/lang/Object;Lj6/c;)Lj6/c;
    .locals 2

    new-instance p1, Lo5/i0;

    iget-boolean v0, p0, Lo5/i0;->g:Z

    iget-object v1, p0, Lo5/i0;->h:Landroid/content/Context;

    invoke-direct {p1, v0, v1, p2}, Lo5/i0;-><init>(ZLandroid/content/Context;Lj6/c;)V

    return-object p1
.end method

.method public final invoke(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
    .locals 0

    check-cast p1, Lf7/u;

    check-cast p2, Lj6/c;

    invoke-virtual {p0, p1, p2}, Lo5/i0;->create(Ljava/lang/Object;Lj6/c;)Lj6/c;

    move-result-object p1

    check-cast p1, Lo5/i0;

    sget-object p2, Lf6/x;->a:Lf6/x;

    invoke-virtual {p1, p2}, Lo5/i0;->invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object p1

    return-object p1
.end method

.method public final invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;
    .locals 2

    invoke-static {p1}, Lf6/a;->e(Ljava/lang/Object;)V

    iget-boolean p1, p0, Lo5/i0;->g:Z

    if-nez p1, :cond_done

    iget-object p1, p0, Lo5/i0;->h:Landroid/content/Context;

    if-eqz p1, :cond_done

    const-string v0, "\u5f53\u524d\u5df2\u662f\u6700\u65b0\u5b9a\u5236\u7248"

    const/4 v1, 0x0

    invoke-static {p1, v0, v1}, Landroid/widget/Toast;->makeText(Landroid/content/Context;Ljava/lang/CharSequence;I)Landroid/widget/Toast;

    move-result-object p1

    invoke-virtual {p1}, Landroid/widget/Toast;->show()V

    :cond_done
    sget-object v0, Lf6/x;->a:Lf6/x;

    return-object v0
.end method
