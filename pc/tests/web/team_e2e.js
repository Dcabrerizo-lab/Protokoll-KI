// Browser-Test der Web-Ansicht (aufgerufen von tests/test_team_web.py): Einladung annehmen, Aufgaben sehen,
// abhaken, neue Aufgabe anlegen, Protokoll öffnen, Handybreite ohne Querscrollen, keine Konsolenfehler.
// Aufruf: node team_e2e.js <Einladungslink> <Ergebnis.json>
const { chromium } = require('playwright');
const fs = require('fs');
(async () => {
  const [link, out] = process.argv.slice(2);
  const res = { steps: [], errors: [] };
  const browser = await chromium.launch();
  try {
    for (const vp of [{ width: 390, height: 844 }, { width: 1280, height: 800 }]) {
      const ctx = await browser.newContext({ ignoreHTTPSErrors: true, viewport: vp, locale: 'de-DE' });
      const page = await ctx.newPage();
      page.on('console', (m) => { if (m.type() === 'error') res.errors.push(m.text()); });
      page.on('pageerror', (e) => res.errors.push(String(e)));
      if (vp.width === 390) {
        await page.goto(link);
        await page.getByRole('heading', { name: 'Einladung in den Teambereich' }).waitFor();
        await page.locator('input').first().fill('Clara Web');
        await page.getByRole('button', { name: 'Beitreten' }).click();
        await page.getByText('Dienstplan Januar erstellen').waitFor({ timeout: 15000 });
        res.steps.push('joined');
        if (page.url().includes('#')) res.errors.push('Geheimnis bleibt in der Adresse: ' + page.url());
        const sw = await page.evaluate(() => document.documentElement.scrollWidth);
        if (sw > 390) res.errors.push('Querscrollen auf dem Handy: ' + sw);
        await page.getByRole('checkbox', { name: 'Erledigt: Dienstplan Januar erstellen' }).check();
        await page.waitForFunction(() => /Stand/.test(document.querySelector('#status').textContent), null, { timeout: 15000 });
        res.steps.push('checked');
        await page.getByRole('button', { name: '+ Aufgabe' }).click();
        await page.locator('dialog textarea').fill('Getränke für die Feier bestellen');
        await page.locator('dialog input[list=owners]').fill('Clara Web');
        await page.locator('dialog input[type=date]').fill('2026-12-18');
        await page.getByRole('button', { name: 'Speichern' }).click();
        await page.getByText('Getränke für die Feier bestellen').waitFor();
        await page.waitForTimeout(500);
        await page.waitForFunction(() => /Stand/.test(document.querySelector('#status').textContent), null, { timeout: 15000 });
        res.steps.push('added');
        await page.getByRole('tab', { name: 'Protokolle' }).click();
        await page.getByText('Teamsitzung Dezember').click();
        await page.getByRole('heading', { name: 'Beschlüsse' }).waitFor();
        await page.getByText('Weihnachtsfeier am 19.12.').waitFor();
        res.steps.push('protocol');
        await page.getByRole('tab', { name: 'Mitglieder' }).click();
        await page.getByText('Anna').first().waitFor();
        res.steps.push('members');
        // Team-Postfach: ist aus, bis es in diesem Browser eingeschaltet wird
        if (!(await page.locator('#tabInbox').isHidden())) res.errors.push('Postfach sichtbar, obwohl nicht eingeschaltet');
        await page.getByRole('checkbox', { name: 'Team-Postfach in diesem Browser anzeigen' }).check();
        await page.getByRole('tab', { name: /^Nachrichten/ }).click();
        await page.getByText('Bitte den Dienstplan bis Freitag prüfen').waitFor();
        await page.getByRole('button', { name: 'Aufgabe: Dienstplan Januar erstellen' }).waitFor();
        await page.locator('textarea').last().fill('Mache ich, danke!');
        await page.getByRole('button', { name: 'Senden' }).click();
        await page.getByText('Mache ich, danke!').waitFor();
        await page.waitForTimeout(500);
        await page.waitForFunction(() => /Stand/.test(document.querySelector('#status').textContent), null, { timeout: 15000 });
        res.steps.push('inbox');
        fs.writeFileSync(out.replace(/\.json$/, '-handy.png'), await page.screenshot({ fullPage: true }));
        res.storage = await page.evaluate(() => localStorage.getItem('pk-team-v1'));
        await ctx.storageState({ path: out + '.state' });
      } else {
        // zweiter Besuch (Rechner): gleicher Browser-Speicher, kein erneuter Link nötig
        await ctx.close();
        const ctx2 = await browser.newContext({ ignoreHTTPSErrors: true, viewport: vp, locale: 'de-DE', storageState: out + '.state' });
        const p2 = await ctx2.newPage();
        p2.on('pageerror', (e) => res.errors.push(String(e)));
        await p2.goto(link.split('#')[0]);
        await p2.getByText('Getränke für die Feier bestellen').waitFor({ timeout: 15000 });
        await p2.getByRole('button', { name: /^Erledigt/ }).click();
        await p2.getByText('Dienstplan Januar erstellen').waitFor();
        fs.writeFileSync(out.replace(/\.json$/, '-pc.png'), await p2.screenshot({ fullPage: true }));
        res.steps.push('revisit');
        await ctx2.close();
        continue;
      }
      await ctx.close();
    }
  } catch (e) {
    res.errors.push('Abbruch: ' + e.message);
  } finally {
    await browser.close();
    fs.writeFileSync(out, JSON.stringify(res));
  }
})();
