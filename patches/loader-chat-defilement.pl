# Chat (ank.gapi.controls.ChatArea) de loader.swf : garde la position de défilement.
# Ruffle remet un texte en haut à chaque changement du champ (texte, largeur, format), Flash Player non :
# le chat remontait donc à chaque message. La position est maintenant lue sur la barre de défilement avant
# de remplacer le texte, puis rendue au texte une fois la mise en page finie.
use strict;
use warnings;

# setTextWithBottomStart() : nombre de registres, puis corps. addScrollBar() : fin, à partir de setScrollBarPosition().
my ($REGISTRES, $TEXTE, $TEXTE_LONG) = (1801244, 1801249, 158);
my ($FIN, $FIN_LONG) = (1800935, 141);

# Constantes de la classe (push type 8), registres (type 4) et instructions AVM1.
my $c = sub { pack 'CC', 8, shift };
my ($STEXT, $TTEXT, $TEXT, $HTML, $INVALIDE, $BARRE, $MAX_AVANT, $MAXSCROLL, $SCROLL, $PLACER, $MATH, $ABS, $POSITION, $VIDE, $LIGNE) =
    map { $c->($_) } 21, 24, 25, 27, 0x3d, 0x49, 0x53, 84, 93, 0x61, 0x62, 0x63, 0x67, 104, 105;
my ($THIS, $I, $CHAMP) = map { pack 'CC', 4, $_ } 1 .. 3;
my $AVANT = "\0p\0";    # propriété ajoutée, this.p : position avant le changement de texte
my $FAUX = pack 'CC', 5, 0;
my $int32 = sub { pack 'Cl<', 7, shift };
my $push = sub { my $v = join '', @_; pack('Cv', 0x96, length $v) . $v };
my $store = sub { pack 'CvC', 0x87, 1, shift };
my $if = sub { pack 'Cvs<', 0x9d, 2, shift };
my $jump = sub { pack 'Cvs<', 0x99, 2, shift };
my ($MEMBER, $SETMEMBER, $GETVAR, $CALL, $ADD, $SUBTRACT, $LESS, $EQUALS, $AND, $OR, $NOT, $DUP, $POP, $INCREMENT) =
    map { chr } 0x4e, 0x4f, 0x1c, 0x52, 0x47, 0x0b, 0x48, 0x49, 0x10, 0x11, 0x12, 0x4c, 0x17, 0x50;

# --- setTextWithBottomStart()
# this.p = this._sbVertical.scrollPosition;
my $texte = $push->($THIS, $AVANT, $THIS, $BARRE) . $MEMBER . $push->($POSITION) . $MEMBER . $SETMEMBER;
# champ = this._tText; champ.text = ""; i = false (vaut 0, en 3 octets de moins);
$texte .= $push->($THIS, $TTEXT) . $MEMBER . $store->(3) . $POP;
$texte .= $push->($CHAMP, $TEXT, $VIDE) . $SETMEMBER . $push->($FAUX) . $store->(2) . $POP;
# while (champ.maxscroll == 1 && i < 50) { champ.text += "\n"; i++; }
my $corps = $push->($CHAMP, $TEXT, $CHAMP, $TEXT) . $MEMBER . $push->($LIGNE) . $ADD . $SETMEMBER;
$corps .= $push->($I) . $INCREMENT . $store->(2) . $POP;
my $boucle = $push->($CHAMP, $MAXSCROLL) . $MEMBER . $push->($int32->(1)) . $EQUALS . $push->($I, $int32->(50)) . $LESS . $AND . $NOT;
$boucle .= $if->(length($corps) + 5) . $corps;
$texte .= $boucle . $jump->(-length($boucle) - 5);
# champ.htmlText += this._sText;
$texte .= $push->($CHAMP, $HTML, $CHAMP, $HTML) . $MEMBER . $push->($THIS, $STEXT) . $MEMBER . $ADD . $SETMEMBER;

# --- fin de addScrollBar()
# Cibles posées d'avance sur la pile, dans l'ordre inverse des affectations de la fin.
my $fin = $push->($THIS, $INVALIDE, $FAUX, $THIS, $BARRE) . $MEMBER . $push->($POSITION, $THIS, $TTEXT) . $MEMBER;
# position = this.p;
# if (Math.abs(position - this._nPreviousMaxscroll) < 6 || this._bInvalidateMaxScrollStop) position = this._tText.maxscroll;
my $bas = $POP . $push->($THIS, $TTEXT) . $MEMBER . $push->($MAXSCROLL) . $MEMBER;
$fin .= $push->($SCROLL, $THIS, $AVANT) . $MEMBER . $DUP . $push->($THIS, $MAX_AVANT) . $MEMBER . $SUBTRACT;
$fin .= $push->($int32->(1), $MATH) . $GETVAR . $push->($ABS) . $CALL . $push->($int32->(6)) . $LESS;
$fin .= $push->($THIS, $INVALIDE) . $MEMBER . $OR . $NOT . $if->(length $bas) . $bas;
# this.setScrollBarPosition();    # bouge la barre, qui renvoie alors sa position au texte : à faire avant
$fin .= $push->($int32->(0), $THIS, $PLACER) . $CALL . $POP;
# this._tText.scroll = position; this._sbVertical.scrollPosition = this._tText.scroll; this._bInvalidateMaxScrollStop = false;
$fin .= $SETMEMBER . $push->($THIS, $TTEXT) . $MEMBER . $push->($SCROLL) . $MEMBER . $SETMEMBER . $SETMEMBER;

# Complète à la taille d'origine ; ce qui suit le saut n'est jamais exécuté.
sub completer {
    my ($code, $taille) = @_;
    my $reste = $taille - length($code) - 5;
    die "code trop long\n" if $reste < 0;
    return $code . $jump->($reste) . $POP x $reste;
}
$texte = completer($texte, $TEXTE_LONG);
$fin = completer($fin, $FIN_LONG);

return {
    fichier  => 'loader.swf',
    md5      => '18c08f5d52aa288fdc83758136373532',
    modifier => sub {
        my ($swf) = @_;
        die "fonctions introuvables\n"
            unless substr($swf, $REGISTRES, 5) eq pack('CvC2', 3, 0x29, 158, 0)
            && substr($swf, $FIN, 14) eq pack('H*', '9609000700000000040108615217');
        substr($swf, $REGISTRES, 1) = chr 4;
        substr($swf, $TEXTE, $TEXTE_LONG) = $texte;
        substr($swf, $FIN, $FIN_LONG) = $fin;
        return $swf;
    },
};
