# Chat (ank.gapi.controls.ChatArea) de loader.swf : garde la position de défilement.
# Ruffle remet un texte en haut à chaque changement du champ (texte, largeur, format), Flash Player non :
# le chat remontait donc à chaque message. La position est maintenant lue sur la barre de défilement avant
# de remplacer le texte, puis rendue au texte une fois la mise en page finie.
use strict;
use warnings;

# setTextWithBottomStart() : nombre de registres, puis corps. addScrollBar() : fin, à partir de setScrollBarPosition().
my ($REGISTERS, $TEXT_BODY, $TEXT_SIZE) = (1801244, 1801249, 158);
my ($TAIL, $TAIL_SIZE) = (1800935, 141);

# Constantes de la classe (push type 8), registres (type 4) et instructions AVM1.
my $c = sub { pack 'CC', 8, shift };
my ($STEXT, $TTEXT, $TEXT, $HTML, $INVALIDATE, $SCROLL_BAR, $PREVIOUS_MAX, $MAXSCROLL, $SCROLL, $SET_SCROLL_BAR, $MATH, $ABS, $POSITION, $EMPTY, $NEWLINE) =
    map { $c->($_) } 21, 24, 25, 27, 0x3d, 0x49, 0x53, 84, 93, 0x61, 0x62, 0x63, 0x67, 104, 105;
my ($THIS, $I, $FIELD) = map { pack 'CC', 4, $_ } 1 .. 3;
my $SAVED = "\0p\0";    # propriété ajoutée, this.p : position avant le changement de texte
my $FALSE = pack 'CC', 5, 0;
my $int32 = sub { pack 'Cl<', 7, shift };
my $push = sub { my $v = join '', @_; pack('Cv', 0x96, length $v) . $v };
my $store = sub { pack 'CvC', 0x87, 1, shift };
my $if = sub { pack 'Cvs<', 0x9d, 2, shift };
my $jump = sub { pack 'Cvs<', 0x99, 2, shift };
my ($MEMBER, $SETMEMBER, $GETVAR, $CALL, $ADD, $SUBTRACT, $LESS, $EQUALS, $AND, $OR, $NOT, $DUP, $POP, $INCREMENT) =
    map { chr } 0x4e, 0x4f, 0x1c, 0x52, 0x47, 0x0b, 0x48, 0x49, 0x10, 0x11, 0x12, 0x4c, 0x17, 0x50;

# --- setTextWithBottomStart()
# this.p = this._sbVertical.scrollPosition;
my $text_code = $push->($THIS, $SAVED, $THIS, $SCROLL_BAR) . $MEMBER . $push->($POSITION) . $MEMBER . $SETMEMBER;
# field = this._tText; field.text = ""; i = false (vaut 0, en 3 octets de moins);
$text_code .= $push->($THIS, $TTEXT) . $MEMBER . $store->(3) . $POP;
$text_code .= $push->($FIELD, $TEXT, $EMPTY) . $SETMEMBER . $push->($FALSE) . $store->(2) . $POP;
# while (field.maxscroll == 1 && i < 50) { field.text += "\n"; i++; }
my $body = $push->($FIELD, $TEXT, $FIELD, $TEXT) . $MEMBER . $push->($NEWLINE) . $ADD . $SETMEMBER;
$body .= $push->($I) . $INCREMENT . $store->(2) . $POP;
my $loop = $push->($FIELD, $MAXSCROLL) . $MEMBER . $push->($int32->(1)) . $EQUALS . $push->($I, $int32->(50)) . $LESS . $AND . $NOT;
$loop .= $if->(length($body) + 5) . $body;
$text_code .= $loop . $jump->(-length($loop) - 5);
# field.htmlText += this._sText;
$text_code .= $push->($FIELD, $HTML, $FIELD, $HTML) . $MEMBER . $push->($THIS, $STEXT) . $MEMBER . $ADD . $SETMEMBER;

# --- fin de addScrollBar()
# Cibles posées d'avance sur la pile, dans l'ordre inverse des affectations de la fin.
my $tail_code = $push->($THIS, $INVALIDATE, $FALSE, $THIS, $SCROLL_BAR) . $MEMBER . $push->($POSITION, $THIS, $TTEXT) . $MEMBER;
# position = this.p;
# if (Math.abs(position - this._nPreviousMaxscroll) < 6 || this._bInvalidateMaxScrollStop) position = this._tText.maxscroll;
my $to_bottom = $POP . $push->($THIS, $TTEXT) . $MEMBER . $push->($MAXSCROLL) . $MEMBER;
$tail_code .= $push->($SCROLL, $THIS, $SAVED) . $MEMBER . $DUP . $push->($THIS, $PREVIOUS_MAX) . $MEMBER . $SUBTRACT;
$tail_code .= $push->($int32->(1), $MATH) . $GETVAR . $push->($ABS) . $CALL . $push->($int32->(6)) . $LESS;
$tail_code .= $push->($THIS, $INVALIDATE) . $MEMBER . $OR . $NOT . $if->(length $to_bottom) . $to_bottom;
# this.setScrollBarPosition();    # bouge la barre, qui renvoie alors sa position au texte : à faire avant
$tail_code .= $push->($int32->(0), $THIS, $SET_SCROLL_BAR) . $CALL . $POP;
# this._tText.scroll = position; this._sbVertical.scrollPosition = this._tText.scroll; this._bInvalidateMaxScrollStop = false;
$tail_code .= $SETMEMBER . $push->($THIS, $TTEXT) . $MEMBER . $push->($SCROLL) . $MEMBER . $SETMEMBER . $SETMEMBER;

# Complète à la taille d'origine ; ce qui suit le saut n'est jamais exécuté.
sub pad {
    my ($code, $size) = @_;
    my $padding = $size - length($code) - 5;
    die "code too long\n" if $padding < 0;
    return $code . $jump->($padding) . $POP x $padding;
}
$text_code = pad($text_code, $TEXT_SIZE);
$tail_code = pad($tail_code, $TAIL_SIZE);

return {
    file  => 'loader.swf',
    md5      => '18c08f5d52aa288fdc83758136373532',
    apply => sub {
        my ($swf) = @_;
        die "functions not found\n"
            unless substr($swf, $REGISTERS, 5) eq pack('CvC2', 3, 0x29, 158, 0)
            && substr($swf, $TAIL, 14) eq pack('H*', '9609000700000000040108615217');
        substr($swf, $REGISTERS, 1) = chr 4;
        substr($swf, $TEXT_BODY, $TEXT_SIZE) = $text_code;
        substr($swf, $TAIL, $TAIL_SIZE) = $tail_code;
        return $swf;
    },
};
