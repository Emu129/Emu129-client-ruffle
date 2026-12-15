#!/usr/bin/perl
# Copie les polices exportées par modules/core.swf (Font1, Font2...) dans loader.swf.
#
#   perl tools/copy-fonts.pl <dossier du client>
#
# Les champs de texte viennent de loader.swf et demandent « Font1 ». Flash Player la trouve dans core.swf,
# Ruffle ne cherche que dans le SWF du champ : sans cette copie, il affiche Arial à la place.
use strict;
use warnings;
use Compress::Zlib;

my ($client) = @ARGV;
die "usage: $0 <client directory>\n" unless defined $client;
my ($EXPORT, $FONT, $ALIGN_ZONES, $FONT_NAME) = (56, 75, 73, 88);

my (%names, %fonts);
for my $tag (tags(load_swf("$client/modules/core.swf"))) {
    my ($code, $body) = @$tag;
    if ($code == $EXPORT) {
        my ($count, $rest) = unpack 'va*', $body;
        for (1 .. $count) {
            (my $id, my $name, $rest) = unpack 'vZ*a*', $rest;
            $names{$id} = $name;
        }
    } elsif ($code == $FONT || $code == $ALIGN_ZONES || $code == $FONT_NAME) {
        push @{ $fonts{ unpack 'v', $body } }, $tag;
    }
}

my $loader = load_swf("$client/loader.swf");
my %taken;
for my $tag (tags($loader)) {
    my ($code, $body) = @$tag;
    $taken{ unpack 'v', $body } = 1 if length $body >= 2;    # large : écarte aussi des numéros libres
    die "loader.swf already contains the fonts\n" if $code == $EXPORT && $body =~ /\0Font1\0/;
}
my ($added, $exports, $count, $free_id) = ('', '', 0, 65000);
for my $id (sort { $a <=> $b } grep { $fonts{$_} } keys %names) {
    $free_id-- while $taken{$free_id};
    $added .= tag($_->[0], pack('v', $free_id) . substr($_->[1], 2)) for @{ $fonts{$id} };
    $exports .= pack 'vZ*', $free_id, $names{$id};
    print "loader.swf: font $names{$id}\n";
    $taken{$free_id} = 1;
    $count++;
}
die "core.swf exports no font\n" unless $count;
$added .= tag($EXPORT, pack('v', $count) . $exports);

# Juste après FileAttributes (69), qui doit rester le premier tag.
my $start = start($loader);
my ($first) = tags($loader);
$start += $first->[2] if $first->[0] == 69;
substr($loader, $start, 0) = $added;
substr($loader, 4, 4) = pack 'V', length $loader;
open my $fh, '>:raw', "$client/loader.swf" or die "loader.swf: $!\n";
print $fh 'CWS', substr($loader, 3, 5), compress(substr($loader, 8), 9) or die "loader.swf: $!\n";
close $fh or die "loader.swf: $!\n";

# SWF décompressé, en-tête compris.
sub load_swf {
    my ($path) = @_;
    open my $fh, '<:raw', $path or die "$path: $!\n";
    local $/;
    my $swf = <$fh>;
    return $swf if substr($swf, 0, 3) eq 'FWS';
    return substr($swf, 0, 8) . (uncompress(substr($swf, 8)) // die "$path: unreadable SWF\n");
}

# Position du premier tag : après le rectangle de la scène, la cadence et le nombre d'images.
sub start {
    my ($swf) = @_;
    my $bits = ord(substr($swf, 8, 1)) >> 3;
    return 8 + int((5 + 4 * $bits + 7) / 8) + 4;
}

# Liste de [code, corps, taille totale].
sub tags {
    my ($swf) = @_;
    my ($p, @tags) = (start($swf));
    while ($p + 2 <= length $swf) {
        my $header = unpack 'v', substr($swf, $p, 2);
        my ($code, $size, $header_size) = ($header >> 6, $header & 63, 2);
        ($size, $header_size) = (unpack('V', substr($swf, $p + 2, 4)), 6) if $size == 63;
        last unless $code;
        push @tags, [$code, substr($swf, $p + $header_size, $size), $header_size + $size];
        $p += $header_size + $size;
    }
    return @tags;
}

sub tag {
    my ($code, $body) = @_;
    return pack('vV', $code << 6 | 63, length $body) . $body;
}
