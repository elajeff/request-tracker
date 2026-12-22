import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { api, createRequest, expand, loginApi, loginUi } from './auth.js';

const titles = page => page.getByRole('region', { name: 'Request queue' }).getByRole('heading', { level: 3 });
const directory = page => page.getByRole('form', { name: /^Staff / });

test("a request created under a status filter it can't match stays out of the list", async ({ page }) => {
  const token = `filter-create-${randomUUID().slice(0, 8)}`;
  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(token);
  const filtered = page.waitForResponse(r => {
    const u = new URL(r.url());
    return u.pathname === '/api/requests' && u.searchParams.get('status') === 'RESOLVED' && u.searchParams.get('q') === token;
  });
  await page.getByRole('combobox', { name: 'Filter by status', exact: true }).selectOption('RESOLVED');
  await filtered;
  await expect(page.getByText('0 matching requests loaded')).toBeVisible();
  await createRequest(page, token);
  await expect(page.locator('#create-notice')).toContainText('Request created');
  await expect(page.getByText('0 matching requests loaded')).toBeVisible();
  await expect(page.getByRole('article', { name: token })).toHaveCount(0);
});

test('a save while more requests load keeps the pages already loaded', async ({ page, request }) => {
  await loginApi(request);
  const token = `load-more-save-${randomUUID().slice(0, 8)}`;
  for (let i = 0; i < 28; i++) await api(request, 'POST', '/api/requests', { title: `${token} ${i}`, description: 'Paging' });
  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(token);
  await expect(titles(page)).toHaveCount(25);
  const { promise: held, resolve: release } = Promise.withResolvers();
  await page.route('**/api/requests?*', async route => {
    if (new URL(route.request().url()).searchParams.has('cursor')) await held;
    await route.continue();
  });
  try {
    const dispatched = page.waitForRequest(r => new URL(r.url()).searchParams.has('cursor'));
    await page.getByRole('button', { name: 'Load more requests' }).click();
    await dispatched;
    const title = `${token} 27`;
    await expand(page.getByRole('article', { name: title, exact: true }));
    await page.getByRole('combobox', { name: `Status for ${title}` }).selectOption('IN_PROGRESS');
    await page.getByRole('button', { name: `Save status for ${title}` }).click();
    await expect(page.getByRole('article', { name: title, exact: true }).locator(':scope > .notice')).toContainText('Status updated');
    release();
    await expect(titles(page)).toHaveCount(28);
    await expect(page.getByRole('combobox', { name: `Status for ${title}` })).toHaveValue('IN_PROGRESS');
  } finally {
    release();
    await page.unrouteAll({ behavior: 'wait' });
  }
});

test('staff backend search stays paginated, resets when cleared and rejects slower old responses', async ({ page, request }) => {
  await loginApi(request);
  const token = `directory-filter-${randomUUID().slice(0, 8)}`;
  const people = [];
  for (let i = 0; i < 35; i++) people.push(await api(request, 'POST', '/api/staff', { name: `${token} ${String(i).padStart(2, '0')}` }));
  const target = people.at(-1);
  await loginUi(page);
  await page.getByText('Manage support staff', { exact: true }).click();
  await expect(directory(page)).toHaveCount(25);
  await expect(page.getByRole('form', { name: `Staff ${target.name}`, exact: true })).toHaveCount(0);
  const searches = [];
  page.on('request', r => {
    const u = new URL(r.url());
    if (u.pathname === '/api/staff') searches.push(u);
  });
  const staffSearch = page.getByRole('searchbox', { name: 'Search staff' });
  await staffSearch.fill(token);
  await expect(directory(page)).toHaveCount(25);
  await expect(page.getByRole('button', { name: 'Load more staff' })).toBeEnabled();
  await staffSearch.press('End');
  await staffSearch.press('Space');
  await expect(staffSearch).toHaveValue(`${token} `);
  await expect(directory(page)).toHaveCount(25);
  await expect(page.getByRole('button', { name: 'Load more staff' })).toBeEnabled();
  expect(searches.filter(u => u.searchParams.get('q') === token && u.searchParams.has('cursor'))).toHaveLength(0);
  await page.getByRole('button', { name: 'Load more staff' }).click();
  await expect(directory(page)).toHaveCount(35);
  await page.getByRole('searchbox', { name: 'Search staff' }).fill('');
  await expect(directory(page)).toHaveCount(25);
  const { promise: held, resolve: release } = Promise.withResolvers();
  const { promise: finished, resolve: finish } = Promise.withResolvers();
  await page.route('**/api/staff?*', async route => {
    if (new URL(route.request().url()).searchParams.get('q') === token) {
      const response = await route.fetch();
      await held;
      await route.fulfill({ response }).catch(() => {});
      finish();
    } else await route.continue();
  });
  const pending = page.waitForRequest(r => new URL(r.url()).pathname === '/api/staff' && new URL(r.url()).searchParams.get('q') === token);
  await page.getByRole('searchbox', { name: 'Search staff' }).fill(token);
  await pending;
  await page.getByRole('searchbox', { name: 'Search staff' }).fill(target.name);
  await expect(directory(page)).toHaveCount(1);
  await expect(page.getByRole('form', { name: `Staff ${target.name}`, exact: true })).toBeVisible();
  release();
  await finished;
  await expect(directory(page)).toHaveCount(1);
  await staffSearch.fill(`${token} absent`);
  await expect(page.getByText('No matching staff.', { exact: true })).toBeVisible();
  expect(searches.some(u => u.searchParams.get('q') === target.name)).toBe(true);
});
