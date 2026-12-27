import asyncio
import os
import aiohttp
from python_snoo.snoo import Snoo

async def main():
    email = os.environ["SNOO_EMAIL"]
    password = os.environ["SNOO_PASSWORD"]

    async with aiohttp.ClientSession() as session:
        snoo = Snoo(email, password, session)
        await snoo.authorize()

        devices = await snoo.get_devices()
        for device in devices:
            print(f"Name: {device.name} | Serial: {device.serialNumber}")

asyncio.run(main())

