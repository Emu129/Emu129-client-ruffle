# File d'attente de l'affichage (ank.utils.QueueEmbedMovieClip) de loader.swf : la vider sans shift().
# Dans Ruffle, shift() recopie toute la liste à chaque retrait. L'ouverture de l'inventaire ou des sorts met des milliers
# d'appels dans cette file, et figeait le jeu plusieurs secondes. La file est maintenant remplacée par une liste vide,
# puis parcourue par indice. Un appel ajouté pendant le parcours attend l'image suivante, comme avant.
use strict;
use warnings;

# runQueue() : nombre de registres, puis corps.
my ($REGISTRES, $CORPS, $TAILLE) = (452634, 452639, 204);

# Constantes de la classe (push type 8), registres (type 4) et instructions AVM1.
my ($ANK, $UTILS, $CLASSE, $FILE, $ANIMATEUR, $IMAGE, $PARAMS, $OBJET, $METHODE, $APPLY, $LONGUEUR) =
    map { pack 'CC', 8, $_ } 0, 1, 2, 8, 0x0a, 0x0b, 0x0f .. 0x13;
my ($APPEL, $I, $SOI, $LISTE) = map { pack 'CC', 4, $_ } 0, 2, 3, 4;
my $int32 = sub { pack 'Cl<', 7, shift };
my $push = sub { my $v = join '', @_; pack('Cv', 0x96, length $v) . $v };
my $store = sub { pack 'CvC', 0x87, 1, shift };
my $if = sub { pack 'Cvs<', 0x9d, 2, shift };
my $jump = sub { pack 'Cvs<', 0x99, 2, shift };
my ($MEMBER, $SETMEMBER, $GETVAR, $CALL, $LESS, $EQUALS, $NOT, $POP, $INCREMENT, $TABLEAU, $DELETE) =
    map { chr } 0x4e, 0x4f, 0x1c, 0x52, 0x48, 0x49, 0x12, 0x17, 0x50, 0x42, 0x3a;

# soi = ank.utils.QueueEmbedMovieClip; liste = soi._aQueue; soi._aQueue = [];
my $code = $push->($ANK) . $GETVAR . $push->($UTILS) . $MEMBER . $push->($CLASSE) . $MEMBER . $store->(3);
$code .= $push->($FILE) . $MEMBER . $store->(4) . $POP;
$code .= $push->($SOI, $FILE, $int32->(0)) . $TABLEAU . $SETMEMBER;
# for (i = 0; i < liste.length; i++) { appel = liste[i]; appel.method.apply(appel.object, appel.params); }
$code .= $push->($int32->(0)) . $store->(2) . $POP;
my $corps = $push->($LISTE, $I) . $MEMBER . $store->(0) . $POP;
$corps .= $push->($APPEL, $PARAMS) . $MEMBER . $push->($APPEL, $OBJET) . $MEMBER;
$corps .= $push->($int32->(2), $APPEL, $METHODE) . $MEMBER . $push->($APPLY) . $CALL . $POP;
$corps .= $push->($I) . $INCREMENT . $store->(2) . $POP;
my $boucle = $push->($I, $LISTE, $LONGUEUR) . $MEMBER . $LESS . $NOT . $if->(length($corps) + 5) . $corps;
$code .= $boucle . $jump->(-length($boucle) - 5);
# if (soi._aQueue.length == 0) delete soi._mcEnterFrame.onEnterFrame;
my $arret = $push->($SOI, $ANIMATEUR) . $MEMBER . $push->($IMAGE) . $DELETE . $POP;
$code .= $push->($SOI, $FILE) . $MEMBER . $push->($LONGUEUR) . $MEMBER . $push->($int32->(0)) . $EQUALS . $NOT;
$code .= $if->(length $arret) . $arret;

# Complète à la taille d'origine ; ce qui suit le saut n'est jamais exécuté.
my $reste = $TAILLE - length($code) - 5;
die "code trop long\n" if $reste < 0;
$code .= $jump->($reste) . $POP x $reste;

return {
    fichier  => 'loader.swf',
    md5      => '18c08f5d52aa288fdc83758136373532',
    modifier => sub {
        my ($swf) = @_;
        die "fonction introuvable\n"
            unless substr($swf, $REGISTRES, 5) eq pack('CvC2', 3, 0x29, $TAILLE, 0)
            && substr($swf, $CORPS, 6) eq pack("H*", "96020008001c");
        substr($swf, $REGISTRES, 1) = chr 5;
        substr($swf, $CORPS, $TAILLE) = $code;
        return $swf;
    },
};
