#!/usr/bin/perl
# Applique tous les patchs de ce dossier à un client Dofus.
#
#   perl patches/apply.pl <dossier du client> [--no-backup]
#
# L'original de chaque SWF modifié est gardé à côté, en « .orig », et sert de départ à chaque application :
# on peut donc relancer la commande après avoir changé un patch.
use strict;
use warnings;
use Compress::Zlib;
use Digest::MD5 qw(md5_hex);
use File::Basename qw(dirname basename);
use File::Spec;

my ($client, $option) = @ARGV;
die "usage: $0 <client directory> [--no-backup]\n"
    if !defined $client || (defined $option && $option ne '--no-backup');

my (%patches, %md5);
my $here = File::Spec->rel2abs(dirname(__FILE__));
opendir my $dir, $here or die "$here: $!\n";
for my $name (sort grep { /\.pl$/ && $_ ne basename(__FILE__) } readdir $dir) {
    my $patch = do "$here/$name";
    die "$name: ", $@ || $! || 'invalid patch', "\n" unless ref $patch eq 'HASH';
    my $file = $patch->{file};
    die "$name: original differs from the other patches of $file\n"
        if exists $md5{$file} && $md5{$file} ne $patch->{md5};
    $md5{$file} = $patch->{md5};
    push @{ $patches{$file} }, [$name, $patch->{apply}];
}
die "no patch found\n" unless %patches;

# Tout est calculé avant la première écriture : une erreur laisse le client intact.
my @outputs;
for my $file (sort keys %patches) {
    my $path = "$client/$file";
    my ($original) = grep { defined && md5_hex($_) eq $md5{$file} }
        map { -e $_ ? read_file($_) : undef } $path, "$path.orig", "$path.origine";    # .origine : ancien nom
    die "$path: neither this file nor its backup is the expected original\n" unless defined $original;
    my $swf = substr($original, 0, 8) . (uncompress(substr($original, 8)) // die "$path: unreadable SWF\n");
    my $size = length $swf;
    for my $patch (@{ $patches{$file} }) {
        my ($name, $apply) = @$patch;
        $swf = $apply->($swf);
        die "$name: the patch must keep the size of the uncompressed SWF\n" unless length $swf == $size;
        print "$file: $name\n";
    }
    push @outputs, [$path, $original, substr($swf, 0, 8) . compress(substr($swf, 8), 9)];
}
for my $output (@outputs) {
    my ($path, $original, $swf) = @$output;
    write_file("$path.orig", $original) unless defined $option || -e "$path.orig" || -e "$path.origine";
    write_file($path, $swf);
}

sub read_file {
    my ($path) = @_;
    open my $fh, '<:raw', $path or die "$path: $!\n";
    local $/;
    return scalar <$fh>;
}

sub write_file {
    my ($path, $content) = @_;
    open my $fh, '>:raw', $path or die "$path: $!\n";
    print $fh $content or die "$path: $!\n";
    close $fh or die "$path: $!\n";
}
