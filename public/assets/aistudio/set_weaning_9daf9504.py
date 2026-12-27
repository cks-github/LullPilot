import asyncio
import logging
import os
import aiohttp
from python_snoo.snoo import Snoo
from python_snoo.containers import SnooLevels

logging.basicConfig(level=logging.INFO)

async def main():
    email = os.environ["SNOO_EMAIL"]
    password = os.environ["SNOO_PASSWORD"]

    def on_update(data):
        print("MQTT update:", data)

    async with aiohttp.ClientSession() as session:
        snoo = Snoo(email, password, session)
        await snoo.authorize()
        devices = await snoo.get_devices()
        device = devices[0]
        print(f"Name: {device.name} | Serial: {device.serialNumber}")

        # Run MQTT listener in the background so it doesn't block set_level()
        mqtt_task = asyncio.create_task(snoo.subscribe_mqtt(device, on_update))
        try:
            # await snoo.set_level(device, SnooLevels.weaning_baseline)
            await snoo.set_level(device, SnooLevels.weaning_baseline, hold=True)
            print("Command sent!")
            await asyncio.sleep(3)
        finally:
            mqtt_task.cancel()
            await asyncio.gather(mqtt_task, return_exceptions=True)
            await snoo.disconnect()

asyncio.run(main())

