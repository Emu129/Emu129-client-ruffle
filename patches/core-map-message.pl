# Changement de carte (dofus.aks.GameActions) : le message « Chargement de la carte » restait parfois affiché.
# Le client attend 50 ms avant d'afficher ce message, et le retire quand la carte est prête. Avec Ruffle, la carte
# peut être prête avant la fin de l'attente : le message arrivait alors après son retrait et restait 40 s.
# Les deux étapes sont échangées : le message d'abord, l'attente ensuite.
#
# loader.swf contient aussi cette fonction, mais celle de core.swf la remplace : c'est la seule à corriger.
use strict;
use warnings;

# Deux blocs qui se suivent : ajout de l'attente, puis ajout du message, à la file d'actions.
my ($START, $WAIT, $MESSAGE) = (6447635, 86, 121);
my $END = pack 'H*', '0403083552' . '17';    # sequencer.addAction(...)

return {
    file  => 'modules/core.swf',
    md5      => '86f85a0554cbc28cf0277f48eb1f6f78',
    apply => sub {
        my ($swf) = @_;
        my $wait_block = substr $swf, $START, $WAIT;
        my $message_block = substr $swf, $START + $WAIT, $MESSAGE;
        die "blocks not found\n"
            unless substr($wait_block, 3, 7) eq pack('H*', '07320000000403')
            && substr($message_block, 3, 2) eq pack('H*', '0842')
            && substr($wait_block, -6) eq $END && substr($message_block, -6) eq $END;
        substr($swf, $START, $WAIT + $MESSAGE) = $message_block . $wait_block;
        return $swf;
    },
};
