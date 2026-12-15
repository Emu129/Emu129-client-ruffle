#!/usr/bin/perl
# Applique tous les patchs de ce dossier à un client Dofus.
#
#   perl patches/appliquer.pl <dossier du client> [--sans-sauvegarde]
#
# L'original de chaque SWF modifié est gardé à côté, en « .origine », et sert de départ à chaque application :
# on peut donc relancer la commande après avoir changé un patch.
use strict;
use warnings;
use Compress::Zlib;
use Digest::MD5 qw(md5_hex);
use File::Basename qw(dirname basename);
use File::Spec;

my ($client, $option) = @ARGV;
die "usage : $0 <dossier du client> [--sans-sauvegarde]\n"
    if !defined $client || (defined $option && $option ne '--sans-sauvegarde');

my (%patchs, %md5);
my $ici = File::Spec->rel2abs(dirname(__FILE__));
opendir my $dir, $ici or die "$ici : $!\n";
for my $nom (sort grep { /\.pl$/ && $_ ne basename(__FILE__) } readdir $dir) {
    my $patch = do "$ici/$nom";
    die "$nom : ", $@ || $! || 'patch invalide', "\n" unless ref $patch eq 'HASH';
    my $fichier = $patch->{fichier};
    die "$nom : original différent de celui des autres patchs de $fichier\n"
        if exists $md5{$fichier} && $md5{$fichier} ne $patch->{md5};
    $md5{$fichier} = $patch->{md5};
    push @{ $patchs{$fichier} }, [$nom, $patch->{modifier}];
}
die "aucun patch trouvé\n" unless %patchs;

# Tout est calculé avant la première écriture : une erreur laisse le client intact.
my @sorties;
for my $fichier (sort keys %patchs) {
    my $chemin = "$client/$fichier";
    my ($original) = grep { defined && md5_hex($_) eq $md5{$fichier} }
        map { -e $_ ? lire($_) : undef } $chemin, "$chemin.origine";
    die "$chemin : ni ce fichier ni sa sauvegarde ne sont l'original attendu\n" unless defined $original;
    my $swf = substr($original, 0, 8) . (uncompress(substr($original, 8)) // die "$chemin : SWF illisible\n");
    my $taille = length $swf;
    for my $patch (@{ $patchs{$fichier} }) {
        my ($nom, $modifier) = @$patch;
        $swf = $modifier->($swf);
        die "$nom : le patch doit garder la taille du SWF décompressé\n" unless length $swf == $taille;
        print "$fichier : $nom\n";
    }
    push @sorties, [$chemin, $original, substr($swf, 0, 8) . compress(substr($swf, 8), 9)];
}
for my $sortie (@sorties) {
    my ($chemin, $original, $swf) = @$sortie;
    ecrire("$chemin.origine", $original) unless defined $option || -e "$chemin.origine";
    ecrire($chemin, $swf);
}

sub lire {
    my ($chemin) = @_;
    open my $fh, '<:raw', $chemin or die "$chemin : $!\n";
    local $/;
    return scalar <$fh>;
}

sub ecrire {
    my ($chemin, $contenu) = @_;
    open my $fh, '>:raw', $chemin or die "$chemin : $!\n";
    print $fh $contenu or die "$chemin : $!\n";
    close $fh or die "$chemin : $!\n";
}
