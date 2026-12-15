#!/usr/bin/perl
# Donne à Ruffle Desktop le nom et l'icône de Dofus, dans le programme lui-même.
#
#   perl tools/brand.pl <programme Ruffle> <dofus.ico> <version> <sortie>
#
# Partout : icône et titre de la fenêtre. Linux : identifiant de la fenêtre, repris par le fichier .desktop.
# Windows : icône et nom du fichier .exe (explorateur, barre des tâches, gestionnaire des tâches).
# La licence de Ruffle demande de garder LICENSE.md à côté du programme.
use strict;
use warnings;
use Digest::MD5 qw(md5_hex);

die "usage: $0 <Ruffle program> <dofus.ico> <version> <output>\n" unless @ARGV == 4;
my ($input, $ico_path, $version, $output) = @ARGV;
my $NAME = 'Dofus';
my ($program, $ico) = (read_file($input), read_file($ico_path));
my @images = ico_images($ico);

# Icône de la fenêtre : 32 x 32 en RGBA. Absente sur Mac, où l'icône vient de l'application.
my ($WINDOW_ICON_MD5, $WINDOW_ICON_SIZE) = ('7edccf0b799befc02571b22c5e75c87c', 32 * 32 * 4);
my ($WINDOW_ICON_MARK, $MARK_OFFSET) = (pack('H*', '6214ff966214ffbd7e1fffe89d2bdf00'), 1713);
my $icons = 0;
for (my $p = 0; ($p = index $program, $WINDOW_ICON_MARK, $p) >= 0; $p++) {
    my $start = $p - $MARK_OFFSET;
    next if $start < 0 || md5_hex(substr $program, $start, $WINDOW_ICON_SIZE) ne $WINDOW_ICON_MD5;
    substr($program, $start, $WINDOW_ICON_SIZE) = window_icon();
    $icons++;
}

# Titre : modèle Rust « Ruffle - {} », longueur, texte, puis 0xC0 (valeur) et 0 (fin). Le nouveau s'arrête au nom.
my $template = "\x09Ruffle - \xC0\0";
my $title = pack 'C/a* x', $NAME;
$title .= "\0" x (length($template) - length $title);
my $titles = $program =~ s/\Q$template\E/$title/g;
die "window title not found\n" unless $titles;

my $app_ids = $program =~ s/rs\.ruffle\.Ruffle/org.emu129.dofus/g;
my $is_windows = substr($program, 0, 2) eq 'MZ';
my $is_linux = substr($program, 0, 4) eq "\x7FELF";
die "window icon not found\n" if !$icons && ($is_windows || $is_linux);
die "window identifier not found\n" if !$app_ids && $is_linux;
replace_resources() if $is_windows;

open my $fh, '>:raw', $output or die "$output: $!\n";
print $fh $program or die "$output: $!\n";
close $fh or die "$output: $!\n";
chmod 0755, $output;

sub read_file {
    my ($path) = @_;
    open my $f, '<:raw', $path or die "$path: $!\n";
    local $/;
    return scalar <$f>;
}

# Images du .ico : [en-tête de 12 octets, données].
sub ico_images {
    my ($data) = @_;
    my $count = unpack 'x4 v', $data;
    return map {
        my $entry = substr $data, 6 + 16 * $_, 16;
        my ($size, $start) = unpack 'x8 V2', $entry;
        [substr($entry, 0, 12), substr($data, $start, $size)];
    } 0 .. $count - 1;
}

# L'image 32 x 32 du .ico : BGRA, ligne du bas en premier.
sub window_icon {
    my ($image) = grep { ord($_->[0]) == 32 } @images;
    die "$ico_path has no 32x32 image\n" unless $image;
    my $pixels = substr $image->[1], 40, $WINDOW_ICON_SIZE;
    my $rgba = join '', map { substr $pixels, 128 * $_, 128 } reverse 0 .. 31;
    $rgba =~ s/(.)(.)(.)(.)/$3$2$1$4/gs;
    return $rgba;
}

# ---------- Ressources Windows ----------

# Réécrit la section .rsrc sur place, à taille égale : icônes, groupe d'icônes et version.
sub replace_resources {
    my $pe = unpack 'x60 V', $program;
    my ($sections, $optional_size) = unpack 'x6 v x12 v', substr $program, $pe, 24;
    my $optional = $pe + 24;
    die "not a 64-bit program\n" unless unpack('v', substr $program, $optional, 2) == 0x20B;
    my $directories = $optional + 112;
    for my $i (0 .. $sections - 1) {
        my $header = $optional + $optional_size + 40 * $i;
        my ($name, $address, $size, $start) = unpack 'Z8 x4 V3', substr $program, $header, 40;
        next unless $name eq '.rsrc';
        my $resources = resource_section($address);
        die "resources too large\n" if length $resources > $size;
        substr($program, $start, $size) = $resources . "\0" x ($size - length $resources);
        substr($program, $directories + 8 * 2, 8) = pack 'V2', $address, length $resources;
        # Une signature éventuelle ne vaut plus rien.
        substr($program, $directories + 8 * 4, 8) = "\0" x 8;
        return;
    }
    die "no resource section\n";
}

sub resource_section {
    my ($address) = @_;
    my $group = pack 'v3', 0, 1, scalar @images;
    $group .= $images[$_][0] . pack 'v', $_ + 1 for 0 .. $#images;
    my @types = (
        [3, map { [$_ + 1, $images[$_][1]] } 0 .. $#images],
        [14, [1, $group]],
        [16, [1, version_info()]],
    );
    # Trois étages de répertoires (type, numéro, langue), puis les descriptions, puis les données.
    my $leaves = 0;
    $leaves += $#$_ for @types;
    my $second = 16 + 8 * @types;
    my $third = $second + 16 * @types + 8 * $leaves;
    my $descriptions = $third + 24 * $leaves;
    my $data_start = $descriptions + 16 * $leaves;
    my $directory = sub { pack 'x12 v2', 0, scalar @_ };
    my ($level1, $level2, $level3, $description, $data) = ($directory->(@types), '', '', '', '');
    for my $type (@types) {
        my ($type_id, @items) = @$type;
        $level1 .= pack 'V2', $type_id, 0x80000000 | ($second + length $level2);
        $level2 .= $directory->(@items);
        for my $item (@items) {
            my ($id, $content) = @$item;
            $level2 .= pack 'V2', $id, 0x80000000 | ($third + length $level3);
            $level3 .= $directory->(1) . pack 'V2', 0x409, $descriptions + length $description;
            $description .= pack 'V4', $address + $data_start + length $data, length $content, 0, 0;
            $data .= $content . "\0" x (-length($content) % 8);
        }
    }
    return $level1 . $level2 . $level3 . $description . $data;
}

sub version_info {
    my @numbers = (split(/\./, $version), 0, 0, 0, 0)[0 .. 3];
    my $binary = pack 'V2 V4 V7', 0xFEEF04BD, 0x10000,
        (($numbers[0] << 16 | $numbers[1]), ($numbers[2] << 16 | $numbers[3])) x 2, 0x3F, 0, 0x40004, 1, 0, 0, 0;
    my %strings = (
        FileDescription => $NAME, ProductName => $NAME, InternalName => $NAME, OriginalFilename => "$NAME.exe",
        FileVersion => $version, ProductVersion => $version,
    );
    my @entries = map { version_node($_, utf16("$strings{$_}\0"), 1) } sort keys %strings;
    return version_node('VS_VERSION_INFO', $binary, 0,
        version_node('StringFileInfo', '', 1, version_node('040904B0', '', 1, @entries)),
        version_node('VarFileInfo', '', 1, version_node('Translation', pack('v2', 0x409, 0x4B0), 0)));
}

# Longueur, longueur de la valeur (en caractères pour un texte), genre, nom, valeur, enfants, alignés sur 4 octets.
sub version_node {
    my ($key, $value, $is_text, @children) = @_;
    my $node = 'x' x 6 . utf16("$key\0");
    $node = align($node) . $value;
    $node = align($node) . $_ for @children;
    substr($node, 0, 6) = pack 'v3', length $node, $is_text ? length($value) / 2 : length $value, $is_text;
    return $node;
}

sub align { my ($data) = @_; return $data . "\0" x (-length($data) % 4) }
sub utf16 { return pack 'v*', unpack 'C*', shift }
