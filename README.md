# MyFolder

MyFolder pitää yhden kansion samansisältöisenä Android-puhelimessa ja
Windows-tietokoneessa puhelimen hotspotin yli. Mikään ei kulje internetin kautta.

Mukana ovat jakokansio, muistiinpanot, tehtävät ja yksittäisten tiedostojen lähetys laitteesta
toiseen. Pidä kansiossa aluksi vain tiedostoja, joista on kopio muualla.

## Asennus

Uusin versio on repon [Releases-sivulla](../../releases). Asenna sama versio kumpaankin laitteeseen.

- Puhelin: lataa `MyFolder-x.y.z.apk` ja salli asennus selaimesta.
- Tietokone: lataa `MyFolder-x.y.z.msi` ja suorita se. Vanhaa versiota ei tarvitse
  sulkea: asennusohjelma sulkee käynnissä olevan MyFolderin itse ja käynnistää uuden
  version taustalle. Windows näyttää SmartScreen-varoituksen, koska pakettia ei ole
  allekirjoitettu ostetulla varmenteella: valitse *Lisätietoja* ja *Suorita kuitenkin*.

## Käyttöönotto

1. Avaa puhelimessa MyFolder ja anna sen pyytämät luvat.
2. Kytke puhelimen hotspot päälle ja yhdistä tietokone siihen.
3. Avaa tietokoneella MyFolder ja valitse **Parita puhelin**. Näytölle tulee QR-koodi.
4. Valitse puhelimessa **Lue QR-koodi** ja osoita kamera koodiin.
5. Kun otsikko on "Yhteys päällä", kansiot synkronoituvat.

Jakokansio on puhelimessa `Sisäinen tallennustila/Jakokansio` ja tietokoneessa
`C:\Users\<nimi>\Jakokansio`. Puhelimen jakovalikossa MyFolderilla on kolme kohdetta:
**Jakokansio** kopioi tiedoston jakokansioon, josta se synkronoituu ja jää molempiin
laitteisiin. **Lähetä tietokoneelle** lähettää tiedoston tietokoneelle jakokansion ohi.
**Uusi muistiinpano** tekee jaetusta tekstistä tai linkistä muistiinpanon.

### Muistiinpanot

Muistiinpanot näkyvät molemmissa laitteissa ja tallentuvat kirjoittaessa. Uusi alkaa
puhelimessa alapalkin plus-painikkeesta, aloitusnäytön widgetistä, sovelluskuvakkeen
pitkästä painalluksesta tai jakovalikon kohdasta **Uusi muistiinpano**. Tietokoneessa se
alkaa kellon viereisestä muistiinpanokuvakkeesta tai ikkunan painikkeesta. Tyhjä
muistiinpano ei tallennu.

Jokainen muistiinpano on oma Markdown-tiedostonsa jakokansion piilotetussa kansiossa
`.muistiinpanot`. Poistetun voi palauttaa 30 päivän ajan. Yksittäisen muistiinpanon voi
suojata salasanalla (AES-256-GCM, avain PBKDF2:lla): otsikko jää näkyviin, eikä unohtunutta
salasanaa voi palauttaa.

### Tehtävät

Tehtävät ovat välilehdellä **Tehtävät** listoissa: tietokoneella listat ovat rinnakkain ja
puhelimessa sivuina. Kunkin listan yläreunan kenttään kirjoitetaan tehtävä, ja Enter lisää sen.
Perään voi kirjoittaa päivän, kellonajan ja toiston: `@huomenna`, `@pe 14:00`, `@12.10.`, `@+3`, `@joka ma`, `@arkisin`. Tehtävää
muokataan napauttamalla, ja sitä voi vetää toiseen paikkaan tai listaan (puhelimessa pitkällä
painalluksella). Mukana ovat myös tägit, useat näkymät, haku, kumoaminen, viikko- ja
päiväkalenteri sekä muistutus tehtävän kellonaikana molemmissa laitteissa.

- Tietokone: **Ctrl+Alt+N** avaa missä tahansa ohjelmassa pienen ikkunan uudelle tehtävälle,
  **Ctrl+Alt+T** tuo MyFolderin esiin ja vie sen pois. Näppäimet voi vaihtaa asetuksissa. F1
  näyttää muut pikanäppäimet.
- Puhelin: aloitusnäytön widget näyttää avoimet tehtävät, ja tehtävän voi merkitä siinä
  valmiiksi.
- Vanhan sovelluksen tiedot tuodaan kohdasta *Asetukset* > *Tehtävien asetukset*. Samassa
  paikassa tehtävät voi viedä tiedostoon.

Tehtävät tallentuvat laitteen omiin tietoihin. Toiselle laitteelle ne kulkevat jakokansion
piilotetussa kansiossa `.tehtavat`, johon kumpikin laite kirjoittaa vain omaa tiedostoaan.
Muutokset yhdistetään kenttä kerrallaan, joten ristiriitatiedostoja ei synny. Poistetun voi
palauttaa 30 päivän ajan.

### Yksittäisen tiedoston lähetys

Lähetetty tiedosto ei mene jakokansioon eikä jää lähettävään laitteeseen kopioksi.

- Puhelimesta: valitse jakovalikosta **Lähetä tietokoneelle**. Tiedosto tallentuu
  tietokoneen kansioon *Ladatut tiedostot*; kansion voi vaihtaa tietokoneen MyFolderissa.
- Tietokoneelta: napsauta tiedostoa hiiren kakkospainikkeella ja valitse **Lähetä
  puhelimeen**, tai valitse *Lähetä kohteeseen* > *Puhelimeen (MyFolder)*. Tiedoston voi
  myös vetää MyFolderin ikkunaan tai valita painikkeella **Valitse tiedostot**. Tiedosto
  tallentuu puhelimen kansioon *Download*; kansion voi vaihtaa puhelimen MyFolderissa.
  Windows 11 näyttää kohdan **Lähetä puhelimeen** vanhassa valikossa: valitse ensin
  *Näytä lisää vaihtoehtoja* tai pidä Vaihto-näppäin pohjassa, kun napsautat.

Jos laitteet eivät ole yhteydessä, tiedosto odottaa jonossa ja lähtee, kun yhteys syntyy.
Tiedosto poistuu jonosta vasta, kun toinen laite on kuitannut tallentaneensa sen.
Katkennut lähetys jatkuu siitä, mihin se jäi. Samannimistä tiedostoa ei koskaan korvata:
uusi saa nimen perään numeron. Vastaanotettu tiedosto saa muokkausajaksi saapumishetken,
joten se näkyy latauskansion kärjessä. Jakokansion synkronoinnissa tiedostot pitävät
alkuperäisen muokkausaikansa.

Tietokoneen MyFolder avautuu, kun napsautat sen kuvaketta tehtäväpalkin oikeassa reunassa
kellon vieressä. Hiiren kakkospainike avaa valikon. Kohdan **Tapahtumat** rivejä voi
poistaa yksitellen tai kaikki kerralla.

Poistetut ja korvatut tiedostot säilyvät roskakorissa (`Jakokansio/.myfolder/trash`),
oletuksena 30 päivää. Painike **Avaa roskakori** näyttää sen sisällön: tiedostot voi
poistaa yksitellen tai kaikki kerralla, ja tiedoston voi palauttaa takaisin
jakokansioon. Samassa näkymässä valitaan säilytysaika ja roskakorin enimmäiskoko,
kummallekin laitteelle erikseen.

Välilehti *Asetukset* näyttää, paljonko jakokansio, roskakori ja keskeneräiset siirrot
vievät tilaa ja paljonko tilaa on vapaana. Ison tiedoston siirrosta näkyy eteneminen, nopeus ja
arvio jäljellä olevasta ajasta. Kun kummallakaan laitteella ei ole mitään kesken,
tila on "Valmista molemmissa laitteissa. Yhteyden voi katkaista."

Jos kumpikin laite muuttaa samaa tiedostoa, uudempi jää nimelle ja vanhempi
tallennetaan viereen nimellä, jossa lukee "ristiriita". Painike **Näytä ristiriidat**
listaa nämä, ja kustakin valitaan, kumpi versio jää vai jäävätkö molemmat.

Jos kansiosta katoaa kerralla vähintään 20 tiedostoa ja vähintään neljännes kaikista,
poistoa ei viedä toiseen laitteeseen ennen kuin käyttäjä vahvistaa sen. Odottava poisto
pysyy odottamassa uusista tiedostoista, ajan kulumisesta ja uudelleenkäynnistyksestä
huolimatta. Tiedostot voi myös hakea takaisin toisesta laitteesta.

Jos jakokansio nimetään uudelleen, siirretään tai katoaa, MyFolder ei luo sitä
uudelleen eikä synkronoi mitään. Se ei siis tulkitse puuttuvaa kansiota niin,
että kaikki olisi poistettu. Sovellus kertoo tilanteesta, ja kansion voi joko
palauttaa paikalleen tai ottaa nykyisen kansion käyttöön, jolloin kansiot
yhdistetään.

## Rakenne

| Moduuli | Sisältö |
| --- | --- |
| `core` | Yhteinen Kotlin-kirjasto, jota molemmat sovellukset käyttävät |
| `ui` | Molempien sovellusten yhteiset näkymät ja ulkoasu (Compose), käännetään kumpaankin |
| `android` | Android-sovellus (Jetpack Compose) |
| `desktop` | Windows-sovellus (Compose for Desktop) |

GitHub Actions (`.github/workflows/ci.yml`) ajaa testit jokaisesta muutoksesta: ytimen testit
Linuxissa ja Windowsissa, tietokonesovelluksen testit ja asennuspaketin kokeilun Windowsissa sekä
laitetestit Android-emulaattoreissa (Android 11, 14, 15 ja 16).

Android-testit ajavat synkronointimoottorin koko testisarjan puhelimen jaetulla
tallennustilalla sekä testin `AppOnDeviceTest`, joka käyttää oikeaa sovellusta samassa
prosessissa ajettavaa "tietokonetta" vastaan. Älä aja niitä omassa puhelimessa, koska ne
poistavat MyFolderin tiedot siitä. Älä myöskään aja tiedostoa `desktop/installer/test-upgrade.ps1`
omalla koneella: se asentaa ja poistaa MyFolderin.

Windows-asennuspaketti viimeistellään (`desktop/installer`): pakettiin lisätään vaihe, joka
sulkee käynnissä olevan MyFolderin ennen tiedostojen vaihtoa ja käynnistää sen asennuksen
jälkeen. Hiiren kakkospainikkeen valikon takana on pieni ohjelma
(`desktop/helper/MyFolderSend.cs`), joka käännetään Windowsin omalla C#-kääntäjällä.

### Julkaisu

Nosta `appVersion` ja `appVersionCode` tiedostossa `gradle.properties` ja laita `main`-haaran
muutoksen viestiin `[julkaisu]`. Kun kaikki testit ovat menneet läpi, APK ja MSI ilmestyvät
Releases-sivulle.

APK allekirjoitetaan avaimella, joka on repon salaisuudessa `SIGNING_KEY` (PKCS#12-tiedosto
base64-muodossa). Avain ei ole repossa. Ilman sitä APK allekirjoitetaan testiavaimella, eikä se
asennu julkaistun version päälle.
