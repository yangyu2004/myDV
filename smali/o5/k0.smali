.class public abstract Lo5/k0;
.super Ljava/lang/Object;
.source "r8-map-id-a9865b84ca854aabc8efa3b6ab91a4d72c7f43f3dad3e5e7f1af8d3a0fd9c9b2"


# static fields
.field public static a:Z

.field public static final b:Li7/g0;

.field public static final c:Li7/g0;


# direct methods
.method static constructor <clinit>()V
    .locals 1

    .line 1
    const/high16 v0, -0x40800000    # -1.0f

    .line 2
    .line 3
    invoke-static {v0}, Ljava/lang/Float;->valueOf(F)Ljava/lang/Float;

    .line 4
    .line 5
    .line 6
    move-result-object v0

    .line 7
    invoke-static {v0}, Li7/x;->b(Ljava/lang/Object;)Li7/g0;

    .line 8
    .line 9
    .line 10
    move-result-object v0

    .line 11
    sput-object v0, Lo5/k0;->b:Li7/g0;

    .line 12
    .line 13
    const/4 v0, 0x0

    .line 14
    invoke-static {v0}, Li7/x;->b(Ljava/lang/Object;)Li7/g0;

    .line 15
    .line 16
    .line 17
    move-result-object v0

    .line 18
    sput-object v0, Lo5/k0;->c:Li7/g0;

    .line 19
    .line 20
    return-void
.end method

.method public static a(Landroid/content/Context;ZLl6/i;)Ljava/lang/Object;
    .locals 3

    if-nez p1, :cond_done

    if-eqz p0, :cond_done

    sget-object v0, Lf7/i0;->a:Lm7/e;

    sget-object v0, Lk7/m;->a:Lg7/d;

    new-instance v1, Lo5/i0;

    const/4 v2, 0x0

    invoke-direct {v1, p1, p0, v2}, Lo5/i0;-><init>(ZLandroid/content/Context;Lj6/c;)V

    invoke-static {v0, v1, p2}, Lf7/x;->A(Lj6/g;Lu6/p;Lj6/c;)Ljava/lang/Object;

    move-result-object p0

    sget-object p1, Lk6/a;->e:Lk6/a;

    if-ne p0, p1, :cond_done

    return-object p0

    :cond_done
    sget-object v0, Lf6/x;->a:Lf6/x;

    return-object v0
.end method
