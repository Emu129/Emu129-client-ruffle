#!/usr/bin/perl
# Copie les polices exportées par modules/core.swf (Font1, Font2...) dans loader.swf.
#
#   perl outils/copier-polices.pl <dossier du client>
#
# Les champs de texte viennent de loader.swf et demandent « Font1 ». Flash Player la trouve dans core.swf,
# Ruffle ne cherche que dans le SWF du champ : sans cette copie, il affiche Arial à la place.
use strict;
use warnings;
use Compress::Zlib;

my ($client) = @ARGV;
die "usage : $0 <dossier du client>\n" unless defined $client;
my ($EXPORT, $POLICE, $MESURES, $NOM) = (56, 75, 73, 88);

my (%noms, %polices);
for my $tag (tags(charger("$client/modules/core.swf"))) {
    my ($code, $corps) = @$tag;
    if ($code == $EXPORT) {
        my ($nombre, $reste) = unpack 'va*', $corps;
        for (1 .. $nombre) {
            (my $id, my $nom, $reste) = unpack 'vZ*a*', $reste;
            $noms{$id} = $nom;
        }
    } elsif ($code == $POLICE || $code == $MESURES || $code == $NOM) {
        push @{ $polices{ unpack 'v', $corps } }, $tag;
    }
}

my $loader = charger("$client/loader.swf");
my %pris;
for my $tag (tags($loader)) {
    my ($code, $corps) = @$tag;
    $pris{ unpack 'v', $corps } = 1 if length $corps >= 2;    # large : écarte aussi des numéros libres
    die "loader.swf contient déjà les polices\n" if $code == $EXPORT && $corps =~ /\0Font1\0/;
}
my ($ajout, $exports, $nombre, $libre) = ('', '', 0, 65000);
for my $id (sort { $a <=> $b } grep { $polices{$_} } keys %noms) {
    $libre-- while $pris{$libre};
    $ajout .= tag($_->[0], pack('v', $libre) . substr($_->[1], 2)) for @{ $polices{$id} };
    $exports .= pack 'vZ*', $libre, $noms{$id};
    print "loader.swf : police $noms{$id}\n";
    $pris{$libre} = 1;
    $nombre++;
}
die "aucune police exportée par core.swf\n" unless $nombre;
$ajout .= tag($EXPORT, pack('v', $nombre) . $exports);

# Juste après FileAttributes (69), qui doit rester le premier tag.
my $debut = debut($loader);
my ($premier) = tags($loader);
$debut += $premier->[2] if $premier->[0] == 69;
substr($loader, $debut, 0) = $ajout;
substr($loader, 4, 4) = pack 'V', length $loader;
open my $fh, '>:raw', "$client/loader.swf" or die "loader.swf : $!\n";
print $fh 'CWS', substr($loader, 3, 5), compress(substr($loader, 8), 9) or die "loader.swf : $!\n";
close $fh or die "loader.swf : $!\n";

# SWF décompressé, en-tête compris.
sub charger {
    my ($chemin) = @_;
    open my $fh, '<:raw', $chemin or die "$chemin : $!\n";
    local $/;
    my $swf = <$fh>;
    return $swf if substr($swf, 0, 3) eq 'FWS';
    return substr($swf, 0, 8) . (uncompress(substr($swf, 8)) // die "$chemin : SWF illisible\n");
}

# Position du premier tag : après le rectangle de la scène, la cadence et le nombre d'images.
sub debut {
    my ($swf) = @_;
    my $bits = ord(substr($swf, 8, 1)) >> 3;
    return 8 + int((5 + 4 * $bits + 7) / 8) + 4;
}

# Liste de [code, corps, taille totale].
sub tags {
    my ($swf) = @_;
    my ($p, @tags) = (debut($swf));
    while ($p + 2 <= length $swf) {
        my $entete = unpack 'v', substr($swf, $p, 2);
        my ($code, $taille, $avant) = ($entete >> 6, $entete & 63, 2);
        ($taille, $avant) = (unpack('V', substr($swf, $p + 2, 4)), 6) if $taille == 63;
        last unless $code;
        push @tags, [$code, substr($swf, $p + $avant, $taille), $avant + $taille];
        $p += $avant + $taille;
    }
    return @tags;
}

sub tag {
    my ($code, $corps) = @_;
    return pack('vV', $code << 6 | 63, length $corps) . $corps;
}
