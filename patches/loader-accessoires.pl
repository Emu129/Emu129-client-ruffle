# Accessoires des personnages (ank.battlefield.GlobalSpriteHandler) de loader.swf : un fichier par accessoire.
# Le client sait déjà charger accessories/type/numéro.swf, dans un mode prévu pour un autre usage. Ce mode est pris
# toujours, pour les accessoires seulement ; les fichiers viennent d'outils/EclaterAccessoires.java, qui dit pourquoi.
use strict;
use warnings;

# applyAccessory() : branche attachMovie() remplacée. onLoadInit() : appel de recursiveGotoAndStop().
my ($BRANCHE, $TAILLE) = (1319052, 198);
my $IMAGE = 1320807;

my ($ACCESSOIRES, $FRAME, $ALLER) = map { pack 'CC', 8, $_ } 0x19, 0x38, 0x32;
my ($CLIP, $NUMERO, $COTE, $DONNEES, $TEMP) = map { pack 'CC', 4, $_ } 2, 3, 4, 7, 9;
my $INDEFINI = chr 3;
my $push = sub { my $v = join '', @_; pack('Cv', 0x96, length $v) . $v };
my $store = sub { pack 'CvC', 0x87, 1, shift };
my ($MEMBER, $EQUALS, $ADD, $DUP, $POP, $CALL) = map { chr } 0x4e, 0x49, 0x47, 0x4c, 0x17, 0x52;

# f = donnees.accessories[numero].frame; if (f != undefined) cote = cote + f;
my $code = $push->($DONNEES, $ACCESSOIRES) . $MEMBER . $push->($NUMERO) . $MEMBER . $push->($FRAME) . $MEMBER;
$code .= $store->(9) . $POP . $push->($TEMP, $INDEFINI) . $EQUALS;
my $ajout = $push->($COTE, $TEMP) . $ADD . $store->(4) . $POP;
$code .= pack('Cvs<', 0x9d, 2, length $ajout) . $ajout;
my $reste = $TAILLE - length($code) - 5;
die "code trop long\n" if $reste < 0;
$code .= pack('Cvs<', 0x99, 2, $reste) . $POP x $reste;

# mc.gotoAndStop(image) : comme avec attachMovie(), sans arrêter les animations contenues dans l'accessoire.
my $aller = $DUP . $POP . $push->(pack('Cl<', 7, 1), $CLIP, $ALLER);

return {
    fichier  => 'loader.swf',
    md5      => '18c08f5d52aa288fdc83758136373532',
    modifier => sub {
        my ($swf) = @_;
        die "fonctions introuvables\n"
            unless substr($swf, $BRANCHE, 12) eq pack('H*', '96020008001c96020008014e')
            && substr($swf, $BRANCHE + $TAILLE, 7) eq pack('H*', '960b0008310701')
            && substr($swf, $IMAGE, 15) eq pack('H*', '960b0004020702000000040108' . '5852');
        substr($swf, $BRANCHE, $TAILLE) = $code;
        substr($swf, $IMAGE, 14) = $aller;
        return $swf;
    },
};
