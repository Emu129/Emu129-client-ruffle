# Accessoires des personnages (ank.battlefield.GlobalSpriteHandler) de loader.swf : un fichier par accessoire.
# Le client sait déjà charger accessories/type/numéro.swf, dans un mode prévu pour un autre usage. Ce mode est pris
# toujours, pour les accessoires seulement ; les fichiers viennent de tools/SplitAccessories.java, qui dit pourquoi.
use strict;
use warnings;

# applyAccessory() : branche attachMovie() remplacée. onLoadInit() : appel de recursiveGotoAndStop().
my ($BRANCH, $SIZE) = (1319052, 198);
my $GOTO_CALL = 1320807;

my ($ACCESSORIES, $FRAME, $GOTO_AND_STOP) = map { pack 'CC', 8, $_ } 0x19, 0x38, 0x32;
my ($CLIP, $INDEX, $SIDE, $DATA, $TEMP) = map { pack 'CC', 4, $_ } 2, 3, 4, 7, 9;
my $UNDEFINED = chr 3;
my $push = sub { my $v = join '', @_; pack('Cv', 0x96, length $v) . $v };
my $store = sub { pack 'CvC', 0x87, 1, shift };
my ($MEMBER, $EQUALS, $ADD, $DUP, $POP, $CALL) = map { chr } 0x4e, 0x49, 0x47, 0x4c, 0x17, 0x52;

# f = data.accessories[index].frame; if (f != undefined) side = side + f;
my $code = $push->($DATA, $ACCESSORIES) . $MEMBER . $push->($INDEX) . $MEMBER . $push->($FRAME) . $MEMBER;
$code .= $store->(9) . $POP . $push->($TEMP, $UNDEFINED) . $EQUALS;
my $append_frame = $push->($SIDE, $TEMP) . $ADD . $store->(4) . $POP;
$code .= pack('Cvs<', 0x9d, 2, length $append_frame) . $append_frame;
my $padding = $SIZE - length($code) - 5;
die "code too long\n" if $padding < 0;
$code .= pack('Cvs<', 0x99, 2, $padding) . $POP x $padding;

# mc.gotoAndStop(frame) : comme avec attachMovie(), sans arrêter les animations contenues dans l'accessoire.
my $goto_frame = $DUP . $POP . $push->(pack('Cl<', 7, 1), $CLIP, $GOTO_AND_STOP);

return {
    file  => 'loader.swf',
    md5      => '18c08f5d52aa288fdc83758136373532',
    apply => sub {
        my ($swf) = @_;
        die "functions not found\n"
            unless substr($swf, $BRANCH, 12) eq pack('H*', '96020008001c96020008014e')
            && substr($swf, $BRANCH + $SIZE, 7) eq pack('H*', '960b0008310701')
            && substr($swf, $GOTO_CALL, 15) eq pack('H*', '960b0004020702000000040108' . '5852');
        substr($swf, $BRANCH, $SIZE) = $code;
        substr($swf, $GOTO_CALL, 14) = $goto_frame;
        return $swf;
    },
};
