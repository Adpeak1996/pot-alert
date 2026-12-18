# Pot Alert

When a pot is about to run out, your screen edges glow in that pot's color and it plays a sound, so you know what to drink without looking at your stats.

![Pot Alert demo](https://raw.githubusercontent.com/Adpeak1996/pot-alert/main/demo.webp)

### How it works

- It warns you once and then goes quiet. The glow fades after a few seconds or as soon as you sip.
- Once you drink and you're back up, it's ready to warn you again next time.
- It only cares about pots you actually have in your inventory, and boosts you've actually drunk.
- The pot you need also gets outlined in your inventory.

### What it covers

- Combat boosts: attack, strength, defence, super combat, ranging, bastion, magic, battlemage, zamorak brew and armadyl brew, including divines, mixes and raid versions. Warns at your Resip at level. Divines warn before they run out if you have another divine, or right when they run out if you only have regular pots, so you don't waste a dose.
- Skilling boosts: fishing, hunter and agility. Warns at your Resip at level.
- Timed pots: overload, smelling salts, anti-venom, antifire, prayer regen, prayer enhance, liquid adrenaline, menaphite remedy, stamina and goading. Warns before they run out.
- Prayer: prayer pots, super restores, sanfew, revitalisation, tears of elidinis, blessed crystal scarabs, moonlight potions and moonlight moths. Warns at your Alert at prayer.
- Moonlight potions count as a prayer pot by default. The Moonlight section lets them count for super combat and defence too.
- Absorption: warns at your Alert at absorption. It only starts watching once you've drunk above that, so starting a dream won't set it off.
- Imbued and saturated heart: warns when it's ready and your magic is low.
- Surge potion: warns when the cooldown is over and your spec is 75% or lower.

Anti-venom and antifire also warn once when they actually run out, even if you're out of pots, so you know to tele. It won't bug you about anti-venom's leftover antipoison part, or the protection you get from ambrosia in ToA.

### Settings worth knowing

- Remind again every: turn this on if you want repeat warnings. 0 means one warning only. It stops after 5 by default, change that with Stop after in Advanced.
- Wait after big stat drop (in Advanced, 6 seconds by default): after a brew or nectar knocks your boosts down, it gives you a few seconds to repot before warning. 0 turns it off.
- Match my weapon (off by default): combat boosts only warn for the style you're using. The rest wait until you swap.
- Brighten dark potions (on by default): makes dark pots like anti-venom and overload easier to see.
- Show screen glow and Highlight pot in inventory (in Advanced): turn either one off if you only want the other, or just the sound. Outline thickness goes from 1 (thin) to 3 (extra bold).
- Only in combat: only warns while you're fighting. Skilling pots still warn.
- Every pot has its own sound, like a snake hiss for anti-venom and dragon breath for antifire. You can pick a different one, use your own .wav, or turn it off for glow only. Volume 0 mutes everything.
- The glow uses the pot's actual color, or you can pick your own. Right-click Color and pick Reset to go back.

There's also a Pot Alert tab in the sidebar where you can test any pot's warning and add your own sounds. It also has quick toggles for the screen glow, inventory outline, only in combat and volume. You can hide it with Show sidebar tab in Advanced.

Found a bug or have an idea? Hit Report an issue at the top of this page.
