# File d'attente de l'affichage (ank.utils.QueueEmbedMovieClip) de loader.swf : la vider sans shift().
# Dans Ruffle, shift() recopie toute la liste à chaque retrait. L'ouverture de l'inventaire ou des sorts met des milliers
# d'appels dans cette file, et figeait le jeu plusieurs secondes. La file est maintenant remplacée par une liste vide,
# puis parcourue par indice. Un appel ajouté pendant le parcours attend l'image suivante, comme avant.
use strict;
use warnings;

# runQueue() : nombre de registres, puis corps.
my ($REGISTERS, $BODY, $SIZE) = (452634, 452639, 204);

# Constantes de la classe (push type 8), registres (type 4) et instructions AVM1.
my ($ANK, $UTILS, $CLASS, $QUEUE, $ANIMATOR, $ENTER_FRAME, $PARAMS, $OBJECT, $METHOD, $APPLY, $LENGTH) =
    map { pack 'CC', 8, $_ } 0, 1, 2, 8, 0x0a, 0x0b, 0x0f .. 0x13;
my ($CALL_ITEM, $I, $SELF, $LIST) = map { pack 'CC', 4, $_ } 0, 2, 3, 4;
my $int32 = sub { pack 'Cl<', 7, shift };
my $push = sub { my $v = join '', @_; pack('Cv', 0x96, length $v) . $v };
my $store = sub { pack 'CvC', 0x87, 1, shift };
my $if = sub { pack 'Cvs<', 0x9d, 2, shift };
my $jump = sub { pack 'Cvs<', 0x99, 2, shift };
my ($MEMBER, $SETMEMBER, $GETVAR, $CALL, $LESS, $EQUALS, $NOT, $POP, $INCREMENT, $INIT_ARRAY, $DELETE) =
    map { chr } 0x4e, 0x4f, 0x1c, 0x52, 0x48, 0x49, 0x12, 0x17, 0x50, 0x42, 0x3a;

# self = ank.utils.QueueEmbedMovieClip; list = self._aQueue; self._aQueue = [];
my $code = $push->($ANK) . $GETVAR . $push->($UTILS) . $MEMBER . $push->($CLASS) . $MEMBER . $store->(3);
$code .= $push->($QUEUE) . $MEMBER . $store->(4) . $POP;
$code .= $push->($SELF, $QUEUE, $int32->(0)) . $INIT_ARRAY . $SETMEMBER;
# for (i = 0; i < list.length; i++) { call = list[i]; call.method.apply(call.object, call.params); }
$code .= $push->($int32->(0)) . $store->(2) . $POP;
my $body = $push->($LIST, $I) . $MEMBER . $store->(0) . $POP;
$body .= $push->($CALL_ITEM, $PARAMS) . $MEMBER . $push->($CALL_ITEM, $OBJECT) . $MEMBER;
$body .= $push->($int32->(2), $CALL_ITEM, $METHOD) . $MEMBER . $push->($APPLY) . $CALL . $POP;
$body .= $push->($I) . $INCREMENT . $store->(2) . $POP;
my $loop = $push->($I, $LIST, $LENGTH) . $MEMBER . $LESS . $NOT . $if->(length($body) + 5) . $body;
$code .= $loop . $jump->(-length($loop) - 5);
# if (self._aQueue.length == 0) delete self._mcEnterFrame.onEnterFrame;
my $stop = $push->($SELF, $ANIMATOR) . $MEMBER . $push->($ENTER_FRAME) . $DELETE . $POP;
$code .= $push->($SELF, $QUEUE) . $MEMBER . $push->($LENGTH) . $MEMBER . $push->($int32->(0)) . $EQUALS . $NOT;
$code .= $if->(length $stop) . $stop;

# Complète à la taille d'origine ; ce qui suit le saut n'est jamais exécuté.
my $padding = $SIZE - length($code) - 5;
die "code too long\n" if $padding < 0;
$code .= $jump->($padding) . $POP x $padding;

return {
    file  => 'loader.swf',
    md5      => '18c08f5d52aa288fdc83758136373532',
    apply => sub {
        my ($swf) = @_;
        die "function not found\n"
            unless substr($swf, $REGISTERS, 5) eq pack('CvC2', 3, 0x29, $SIZE, 0)
            && substr($swf, $BODY, 6) eq pack("H*", "96020008001c");
        substr($swf, $REGISTERS, 1) = chr 5;
        substr($swf, $BODY, $SIZE) = $code;
        return $swf;
    },
};
