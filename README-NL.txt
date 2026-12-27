NEONMONEYSPAWNERS - BRONPROJECT

BELANGRIJK
Dit ZIP-bestand bevat de pluginbroncode en een automatische GitHub Actions-buildworkflow.
Het bevat nog GEEN kant-en-klare JAR. In deze omgeving is geen Java 25/Gradle-installatie
met internettoegang beschikbaar om de Paper 26.3- en Vault-afhankelijkheden op te halen
en een echte JAR te compileren. Ik wil je geen nep- of ongeteste JAR geven.

FUNCTIES
- Spawner-items worden met /nms give <speler> <mob> [aantal] gegeven.
- Na plaatsen is het een geldgenerator: geen mobs, items, drops of XP.
- Geld wordt per seconde opgebouwd en opgeslagen op de spawner.
- Offline inkomsten worden berekend wanneer de spawner opnieuw wordt geopend.
- Rechtermuisknop opent de GUI; de eigenaar haalt daar het saldo op.
- Geen upgrades en geen holograms.
- Vault vereist een economy-provider, bijvoorbeeld EssentialsX Economy.

BOUWEN VIA GITHUB ACTIONS (zonder zelf Java te programmeren)
1. Maak een GitHub-account als je er nog geen hebt.
2. Maak een nieuwe repository, bijvoorbeeld NeonMoneySpawners.
3. Upload alle bestanden en mappen uit deze ZIP naar de repository-root.
4. Open het tabblad Actions en schakel Actions in als GitHub daarom vraagt.
5. Kies 'Build NeonMoneySpawners' en klik 'Run workflow'.
6. Als de build groen is, open je de run en download je onder Artifacts het bestand NeonMoneySpawners.
7. Pak de download uit. Zet NeonMoneySpawners-1.0.0.jar in de plugins-map van je Paper-server.
8. Zorg dat Vault én een economy-provider (bijvoorbeeld EssentialsX Economy) zijn geïnstalleerd.
9. Herstart de server. Pas daarna plugins/NeonMoneySpawners/config.yml aan en gebruik /nms reload.

COMMANDS
/nms give <player> <mob> [amount]
/nms reload
Permission: neonmoneyspawners.admin (default: op)

VOORBEELD
/nms give Steve ZOMBIE 1
/nms give Steve BLAZE 1

LET OP
- Maak eerst een backup en test op een testserver.
- Deze eerste versie moet nog op jouw exacte Paper-build getest worden.
- De config bevat voorbeeldbedragen; pas die aan naar jouw economie.
